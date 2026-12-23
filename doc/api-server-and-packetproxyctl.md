# API サーバーと packetproxyctl

PacketProxy を画面なしで動かし、別の端末から `packetproxyctl` で状態を確認する手順です。画面の無い環境で動かす場合や、スクリプトから状態を確認する場合に使用します。

## 必要なもの

- Java 21 以降

`packetproxyctl` は、環境変数 `JAVA_HOME` の Java で動きます。`JAVA_HOME` が無い場合は、`PATH` にある `java` で動きます。jenv を使っている場合は、`JAVA_HOME` を設定すると、jenv の処理を挟まない分、起動が速くなります。

## packetproxyctl のインストール

PacketProxy のリポジトリのディレクトリで、次のコマンドを実行します。`~/.local/bin` は、`PATH` の通ったディレクトリに読み替えてください。

```sh
./gradlew installDist
mkdir -p ~/.local/bin
ln -s "$PWD/build/install/PacketProxy/bin/packetproxyctl" ~/.local/bin/packetproxyctl
packetproxyctl --help
```

リンクの作成は最初の1回だけです。リポジトリを更新したあとに `./gradlew installDist` か `./gradlew server` を実行すると、同じリンクから新しい版が動きます。リポジトリのディレクトリを移動した場合は、リンクを作り直してください。

## サーバーの起動

```sh
./gradlew server
```

`Server mode is running.` と表示されたら起動は完了です。Ctrl+C で終了します。

オプションは `--args` で渡します。

```sh
./gradlew server --args='--api-port=32400 --settings-json=/path/to/settings.json'
```

|         オプション          |                      内容                       |
|------------------------|-----------------------------------------------|
| `--api-port=N`         | API のポート。既定は 32351。使用中のポートを指定すると、エラーを表示して終了する |
| `--settings-json=PATH` | 起動時に読み込む設定ファイル                                |

`--settings-json` を渡すと、保存されている待ち受けポート・サーバー・書き換え・SSL の素通しの設定が、ファイルの内容に置き換わります。4つの項目はどれも省略できません。次の例は、18080 番で HTTP プロキシを待ち受ける設定です。

```json
{
  "listenPorts": [
    {
      "id": 1,
      "enabled": true,
      "ca_name": "PacketProxy CA",
      "port": 18080,
      "type": "HTTP_PROXY",
      "server_id": 0
    }
  ],
  "servers": [],
  "modifications": [],
  "sslPassThroughs": []
}
```

設定と履歴は `~/.packetproxy/db/resources.sqlite3` に保存されます。画面で開いたプロジェクトは別のファイルに保存されます。

## packetproxyctl の使用方法

```sh
packetproxyctl status
packetproxyctl status --json
```

- `status` は、版・プロセス番号・データベース・API のアドレス・待ち受けポートを表示します。
- `--json` は、API の応答をそのまま表示します。
- サーバーの `--api-port` を変えた場合は、`packetproxyctl` にも `--api-port N` を渡します。

| 終了コード |      意味       |
|-------|---------------|
| 0     | 成功            |
| 1     | API のエラーなどの失敗 |
| 2     | 使用方法の誤り       |
| 3     | 接続できない        |

## API

|     メソッドとパス      | 内容 |
|------------------|----|
| `GET /v1/status` | 状態 |

エラーは `{"error": {"code": "...", "message": "..."}}` の形で返ります。

- API は `127.0.0.1` だけで待ち受けます。ほかの端末からは接続できません。
- すべての要求に `Authorization: Bearer <トークン>` が必要です。トークンは起動のたびに変わり、`~/.packetproxy/api/<ポート>.json` に保存されます。このファイルは起動した利用者だけが読め、終了時に削除されます。
- ブラウザで開いたページからの要求を防ぐため、`Origin` ヘッダの付いた要求と、`Host` が `localhost`・`127.0.0.1`・`[::1]` のどれでもない要求は拒否します。
- 同じ利用者が動かすほかのプログラムからの要求は防げません。
- 通信を中継する待ち受けポートは、画面つきの起動と同じく、すべてのネットワークで待ち受けます。

