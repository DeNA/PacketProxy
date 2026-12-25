/*
 * Copyright 2019 DeNA Co., Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package packetproxy.model;

import static packetproxy.model.PropertyChangeEventType.DATABASE_MESSAGE;
import static packetproxy.model.PropertyChangeEventType.PACKETS;
import static packetproxy.util.Logging.errWithStackTrace;
import static packetproxy.util.Logging.log;

import com.j256.ormlite.dao.Dao;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.beans.PropertyChangeSupport;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.swing.JOptionPane;
import packetproxy.common.Logger;
import packetproxy.model.Database.DatabaseMessage;

public class Packets implements PropertyChangeListener {

	private static Packets instance;
	private PropertyChangeSupport changes = new PropertyChangeSupport(this);

	public static Packets getInstance(boolean restore) throws Exception {
		if (instance == null) {

			instance = new Packets(restore);
		}
		return instance;
	}

	public static Packets getInstance() throws Exception {
		if (instance == null) {

			// 初期化前に通信が走り実行されるとDrop Tableされるので例外を投げる
			throw new Exception("Packets インスタンスが作成されていません。");
		}
		return instance;
	}

	public void addPropertyChangeListener(PropertyChangeListener listener) {
		changes.addPropertyChangeListener(listener);
	}

	public void removePropertyChangeListener(PropertyChangeListener listener) {
		changes.removePropertyChangeListener(listener);
	}

	private Database database;
	private Dao<Packet, Integer> dao;
	private ExecutorService executor;

	private Packets(boolean restore) throws Exception {
		database = Database.getInstance();
		database.addPropertyChangeListener(this);
		dao = database.createTable(Packet.class);
		if (restore) {

			addMissingColumns();
			if (!isLatestVersion()) {

				RecreateTable();
			}
			log("load history...");
			log("load %d records.", dao.countOf());
		}
		executor = Executors.newSingleThreadExecutor();
	}

	// TODO できれば非同期でやる（大きいデータのときに数秒止まってしまうので）
	public void create(Packet packet) throws Exception {
		synchronized (dao) {
			dao.createIfNotExists(packet);
		}
		firePropertyChange();
	}

	public void refresh() {
		firePropertyChange();
	}

	public void updateSync(Packet packet) throws Exception {
		if (database.isAlertFileSize()) {

			firePropertyChange(true);
		}
		Dao.CreateOrUpdateStatus status;
		synchronized (dao) {
			status = dao.createOrUpdate(packet);
		}
		if (status.isCreated()) {

			firePropertyChange(packet.getId() * -1);
		} else {

			firePropertyChange(packet.getId());
		}
	}

	public void update(Packet packet) throws Exception {
		Runnable task = new Runnable() {

			public void run() {
				try {

					updateSync(packet);
				} catch (Exception e) {

					errWithStackTrace(e);
				}
			}
		};
		executor.execute(task);
	}

	public void deleteAll() throws Exception {
		synchronized (dao) {
			dao.deleteBuilder().delete();
		}
		firePropertyChange();
	}

	public void delete(Packet packet) throws Exception {
		synchronized (dao) {
			dao.delete(packet);
		}
		firePropertyChange();
	}

	public long countOf() throws Exception {
		return dao.countOf();
	}

	public Packet query(int id) throws Exception {
		return dao.queryForId(id);
	}

	public List<Packet> queryAllIdsAndColors() throws Exception {
		return dao.queryBuilder().selectColumns("id", "color", "direction", "group", "encoder_name", "resend_batch_id",
				"resend_source_id").orderBy("id", true).query();
	}

	public List<Packet> queryRange(long offset, long limit) throws Exception {
		return dao.queryBuilder().offset(offset).limit(limit).orderBy("id", true).query();
	}

	public List<Packet> queryAll() throws Exception {
		return dao.queryBuilder().orderBy("id", true).query();
	}

	public List<Packet> queryMoreThan(int date) throws Exception {
		return dao.queryBuilder().where().gt("id", date).query();
	}

	public List<Packet> queryFullText(String search, int start) throws Exception {
		return dao.queryBuilder().selectColumns("group").where().ge("id", start).and()
				.like("decoded_data", String.format("%%%s%%", search)).query();
	}

	public List<Packet> queryFullTextById(String search, int id) throws Exception {
		return dao.queryBuilder().selectColumns("group").where().eq("id", id).and()
				.like("decoded_data", String.format("%%%s%%", search)).query();
	}

	// case sensitive full text search
	public List<Packet> queryFullText(String search) throws Exception {
		// ORMLite does not support glob statement.
		String query = String.format("SELECT `group`,`id` FROM `packets` WHERE `decoded_data` GLOB '*%s*';", search);
		return dao.queryRaw(query, dao.getRawRowMapper()).getResults();
	}

	// case insensitive full text search
	public List<Packet> queryFullText_i(String search) throws Exception {
		return dao.queryBuilder().selectColumns("group").where().like("decoded_data", String.format("%%%s%%", search))
				.query();
	}

	public void firePropertyChange() {
		changes.firePropertyChange(PACKETS.toString(), null, null);
	}

	public void firePropertyChange(Object arg) {
		changes.firePropertyChange(PACKETS.toString(), null, arg);
	}

	public String outputAllPackets(String filename) throws Exception {
		Logger logger = new Logger(queryAll());
		return logger.outputToFile(filename);
	}

	public boolean isEmpty() throws Exception {
		return dao.queryBuilder().limit(1L).query().isEmpty();
	}

	public void handleDatabaseMessage(DatabaseMessage message) {
		try {

			switch (message) {
				case PAUSE :
					// TODO ロックを取る
					break;
				case RESUME :
					// TODO ロックを解除
					break;
				case DISCONNECT_NOW :
					break;
				case RECONNECT :
					database = Database.getInstance();
					dao = database.createTable(Packet.class);
					// ファイル読み込み時に、あとから足した列が無ければ追加する
					addMissingColumns();
					firePropertyChange(message);
					break;
				case RECREATE :
					database = Database.getInstance();
					dao = database.createTable(Packet.class);
					break;
				default :
					break;
			}
		} catch (Exception e) {

			errWithStackTrace(e);
		}
	}

	/** 最新の packets テーブルの列と型（並びは CREATE TABLE の順） */
	private static final Map<String, String> LATEST_COLUMNS = new LinkedHashMap<>();

	static {
		String[][] columns = {{"id", "INTEGER"}, {"direction", "VARCHAR"}, {"decoded_data", "BLOB"},
				{"modified_data", "BLOB"}, {"sent_data", "BLOB"}, {"received_data", "BLOB"}, {"listen_port", "INTEGER"},
				{"client_ip", "VARCHAR"}, {"client_port", "INTEGER"}, {"server_ip", "VARCHAR"},
				{"server_name", "VARCHAR"}, {"server_port", "INTEGER"}, {"use_ssl", "BOOLEAN"},
				{"content_type", "VARCHAR"}, {"encoder_name", "VARCHAR"}, {"alpn", "VARCHAR"}, {"modified", "BOOLEAN"},
				{"resend", "BOOLEAN"}, {"date", "BIGINT"}, {"conn", "INTEGER"}, {"group", "BIGINT"},
				{"color", "VARCHAR"}, {"job_id", "VARCHAR"}, {"temporary_id", "VARCHAR"}, {"resend_batch_id", "BIGINT"},
				{"resend_source_id", "INTEGER"}};
		for (String[] column : columns) {

			LATEST_COLUMNS.put(column[0], column[1]);
		}
	}

	/** あとから足した列（ALTER TABLE で追加できるもの） */
	private static final String[] ADDABLE_COLUMNS = {"color", "job_id", "temporary_id", "resend_batch_id",
			"resend_source_id"};

	/** packets テーブルの今の列名と型を、PRAGMA table_info で取る */
	private Map<String, String> currentColumns() throws Exception {
		Map<String, String> columns = new LinkedHashMap<>();
		for (String[] row : dao.queryRaw("PRAGMA table_info(`packets`)").getResults()) {

			// row: cid, name, type, notnull, dflt_value, pk
			columns.put(row[1], row[2]);
		}
		return columns;
	}

	/** あとから足した列が無ければ追加する。CREATE 文の文字列ではなく列の有無で判定するので、何度呼んでも同じ結果になる */
	private void addMissingColumns() throws Exception {
		Set<String> existing = new HashSet<>(currentColumns().keySet());
		for (String column : ADDABLE_COLUMNS) {

			if (!existing.contains(column)) {

				dao.executeRaw("ALTER TABLE `packets` ADD COLUMN `" + column + "` " + LATEST_COLUMNS.get(column));
			}
		}
	}

	/** 列の名前と型が最新と同じか。ALTER TABLE で足した列は CREATE 文の文字列が変わるので、文字列では比べない */
	private boolean isLatestVersion() throws Exception {
		return currentColumns().equals(LATEST_COLUMNS);
	}

	private void RecreateTable() throws Exception {
		int option = JOptionPane.showConfirmDialog(null, "packetsテーブルの形式が更新されているため\n現在のテーブルを削除して再起動しても良いですか？",
				"テーブルの更新", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
		if (option == JOptionPane.YES_OPTION) {

			database.dropTable(Packet.class);
			dao = database.createTable(Packet.class);
		}
	}

	@Override
	public void propertyChange(PropertyChangeEvent evt) {
		if (DATABASE_MESSAGE.matches(evt)) {

			DatabaseMessage message = (DatabaseMessage) evt.getNewValue();
			handleDatabaseMessage(message);
		}
	}
}
