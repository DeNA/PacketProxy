# PacketProxy MCP サーバーのツール一覧

## 概要

PacketProxy の MCP サーバーで使えるツールと、そのパラメータをまとめます。
MCP クライアントの設定は [PacketProxy MCP サーバーの使い方](mcp-server-setting-guide.md) にあります。

どのツールも、パラメータ `access_token` に AccessToken を取ります。
ブリッジの環境変数 `PACKETPROXY_ACCESS_TOKEN` を設定していれば、ブリッジが自動で付けるので書かなくて済みます。

|          ツール           |              できること               |
|------------------------|----------------------------------|
| `get_history`          | 履歴の一覧を、絞り込み・並べ替えて取る              |
| `get_packet_detail`    | 1つのパケットの中身を取る                    |
| `get_logs`             | PacketProxy のログを取る               |
| `get_config`           | 設定を取る                            |
| `update_config`        | 設定を書き換える                         |
| `restore_config`       | `update_config` が作ったバックアップへ設定を戻す |
| `resend_packet`        | 1つのパケットを、書き換えて・繰り返して送り直す         |
| `bulk_send`            | 複数のパケットをまとめて送り直す                 |
| `call_vulcheck_helper` | VulCheck の値を差し込んで送る              |
| `get_job_status`       | 送ったパケットの応答が揃ったかを見る               |

## 履歴を読む

### `get_history`

履歴の一覧を取ります。

|  パラメータ   |  型  |    既定     |             意味             |
|----------|-----|-----------|----------------------------|
| `limit`  | 整数  | 100       | 取る件数。1〜1000                |
| `offset` | 整数  | 0         | 先頭から飛ばす件数                  |
| `filter` | 文字列 | なし        | 絞り込みの条件。書き方は「絞り込みの書き方」の節   |
| `order`  | 文字列 | `id desc` | 並べ方。`<列> asc` か `<列> desc` |

`order` に使える列は、`id`・`length`・`client_ip`・`client_port`・`server_ip`・`server_port`・`time`・`resend`・`modified`・`type`・`encode`・`group`・`method`・`url`・`status` です。

### `get_packet_detail`

1つのパケットのヘッダーと本文を取ります。

|     パラメータ      |  型  |   既定    |                        意味                         |
|----------------|-----|---------|---------------------------------------------------|
| `packet_id`    | 整数  | 必須      | パケットの ID                                          |
| `include_body` | 真偽値 | `true`  | 本文を含める                                            |
| `include_pair` | 真偽値 | `false` | 対になるパケットも取る。リクエストを指定したらレスポンスを、レスポンスを指定したらリクエストを返す |

### `get_logs`

PacketProxy の Log タブに出るログを取ります。

|  パラメータ   |  型  |   既定   |                                               意味                                                |
|----------|-----|--------|-------------------------------------------------------------------------------------------------|
| `level`  | 文字列 | `info` | `debug`・`info`・`warn`・`error` のどれか                                                              |
| `limit`  | 整数  | 100    | 取る件数。1〜1000                                                                                     |
| `since`  | 文字列 | なし     | この時刻より後のログだけを取る。ISO 8601（例: `2025-01-15T00:00:00Z`。末尾が `Z` なら UTC、付けなければ PacketProxy を動かす端末の時刻） |
| `filter` | 文字列 | なし     | ログの文に当てる正規表現                                                                                    |

### 絞り込みの書き方

`get_history` の `filter` は、History タブの絞り込みと同じ書き方です。

使える列は、`id`・`request`・`response`・`length`・`client_ip`・`client_port`・`server_ip`・`server_port`・`time`・`resend`・`modified`・`type`・`encode`・`alpn`・`group`・`full_text`・`full_text_i` です。
`full_text` はパケット全体を大文字と小文字を区別して、`full_text_i` は区別せずに探します。
メソッド・URL・ステータスコードで絞るときは、`full_text` に正規表現を当てます。

|    演算子    |    意味     |                      例                      |
|-----------|-----------|---------------------------------------------|
| `==`      | 等しい       | `type == HTTP`                              |
| `!=`      | 等しくない     | `server_port != 443`                        |
| `>=`・`<=` | 以上・以下     | `length >= 1000`                            |
| `=~`      | 正規表現に合う   | `full_text_i =~ authorization`              |
| `!~`      | 正規表現に合わない | `full_text !~ /static/`                     |
| `&&`      | かつ        | `client_port == 80 && server_port == 443`   |
| `\|\|`    | または       | `server_port == 80 \|\| server_port == 443` |

## 設定を読み書きする

この節のツールは、Options タブの Import/Export configs (Experimental) の Enabled にチェックが入っているときだけ動きます。
扱える設定は、Listen Ports・Servers・Modifications・SSL Pass Through の4つです。

### `get_config`

設定を JSON で取ります。

|    パラメータ     |   型    | 既定  |                                 意味                                  |
|--------------|--------|-----|---------------------------------------------------------------------|
| `categories` | 文字列の配列 | すべて | 取る設定。`listenPorts`・`servers`・`modifications`・`sslPassThroughs` から選ぶ |

### `update_config`

設定を、渡した JSON で置き換えます。
一部だけを渡すと、渡さなかった項目は消えます。
`get_config` で今の設定を取り、変えたいところだけを直して、全体を渡します。

|       パラメータ       |   型    |   既定    |                                           意味                                           |
|-------------------|--------|---------|----------------------------------------------------------------------------------------|
| `config_json`     | オブジェクト | 必須      | 設定の全体。`listenPorts`・`servers`・`modifications`・`sslPassThroughs` の4つの配列をすべて含める（空の配列でよい） |
| `backup`          | 真偽値    | `true`  | 書き換える前の設定をバックアップに残す                                                                    |
| `suppress_dialog` | 真偽値    | `false` | PacketProxy の画面に確認のダイアログを出さずに書き換える                                                     |

`suppress_dialog` が `false` のときは、PacketProxy の画面で「はい」を選んだときだけ書き換わります。

バックアップは、PacketProxy を起動したディレクトリの `backup/` に `backup_<UTC の日時>.json` として残ります。
書き換えが断られたときは、バックアップを残しません。
結果の `backup_info.backup_id` が、`restore_config` に渡す ID です。

### `restore_config`

`update_config` が残したバックアップへ設定を戻します。
戻す前の設定も、新しいバックアップとして残ります。

|       パラメータ       |  型  |   既定    |                     意味                      |
|-------------------|-----|---------|---------------------------------------------|
| `backup_id`       | 文字列 | 必須      | バックアップの ID（例: `backup_20250103_120000_123`） |
| `suppress_dialog` | 真偽値 | `false` | 確認のダイアログを出さずに戻す                             |

## パケットを送る

送ったパケットは履歴に残り、結果の `job_id` で `get_job_status` から応答を追えます。

### `resend_packet`

1つのパケットを送り直します。
書き換えてから送る・繰り返し送ることもできます。

|           パラメータ           |  型  |   既定    |                意味                |
|---------------------------|-----|---------|----------------------------------|
| `packet_id`               | 整数  | 必須      | 送り直すパケットの ID                     |
| `count`                   | 整数  | 1       | 送る回数                             |
| `interval_ms`             | 整数  | 0       | 送る間隔（ミリ秒）                        |
| `modifications`           | 配列  | なし      | 送る前の書き換え。書き方は「書き換えの書き方」の節        |
| `allow_duplicate_headers` | 真偽値 | `false` | ヘッダーを足すとき、同じ名前のヘッダーがあっても置き換えずに足す |

### `bulk_send`

複数のパケットをまとめて送り直します。

|           パラメータ           |   型   |     既定     |                   意味                    |
|---------------------------|-------|------------|-----------------------------------------|
| `packet_ids`              | 整数の配列 | 必須         | 送り直すパケットの ID。1〜100個                     |
| `mode`                    | 文字列   | `parallel` | `parallel` は同時に送る。`sequential` は順に送る    |
| `count`                   | 整数    | 1          | パケットごとに送る回数                             |
| `interval_ms`             | 整数    | 0          | 送る間隔（ミリ秒）。`sequential` のときだけ効く          |
| `modifications`           | 配列    | なし         | すべてのパケットに当てる書き換え。`resend_packet` と同じ書き方 |
| `regex_params`            | 配列    | なし         | パケットごとに変える書き換え                          |
| `allow_duplicate_headers` | 真偽値   | `false`    | `resend_packet` と同じ                     |

`regex_params` の各要素は次のとおりです。

|        キー        |  型  |                          意味                           |
|------------------|-----|-------------------------------------------------------|
| `pattern`        | 文字列 | 書き換える箇所に合う正規表現。合ったところすべてを書き換える                        |
| `value_template` | 文字列 | 合った箇所に入れる文字列。下の「書き換えの書き方」の変数と `{{packet_index}}` が使える |
| `packet_index`   | 整数  | 当てるパケットの位置（`packet_ids` の中の 0 から数えた順）。書かなければすべてのパケット  |

### `call_vulcheck_helper`

VulCheck Helper タブと同じ値（`Number` なら負の数・0・桁あふれする数など）を、パケットの決めた箇所に1つずつ入れて送ります。
使える種類は `Number` と `JWT` です。

|       パラメータ        |  型  |      既定      |                    意味                    |
|--------------------|-----|--------------|------------------------------------------|
| `packet_id`        | 整数  | 必須           | もとにするパケットの ID                            |
| `vulcheck_type`    | 文字列 | 必須           | `Number` か `JWT`。`list` にすると、使える種類の一覧を返す |
| `target_locations` | 配列  | 必須           | 値を入れる箇所                                  |
| `mode`             | 文字列 | `sequential` | `sequential` は順に送る。`parallel` は同時に送る     |
| `interval_ms`      | 整数  | 100          | 送る間隔（ミリ秒）。`sequential` のときだけ効く           |
| `max_payloads`     | 整数  | 50           | 1つの箇所に入れる値の数の上限。最大 1000                  |

`target_locations` の各要素は、正規表現か位置のどちらかで書きます。

|      キー       |  型  |                                 意味                                 |
|---------------|-----|--------------------------------------------------------------------|
| `pattern`     | 文字列 | 値を入れる箇所に合う正規表現。合ったところすべてに入れる                                       |
| `replacement` | 文字列 | 合った箇所を置き換える文字列。`$1` が入れる値になる（例: `userId=$1`）。書かなければ合った箇所全体を値で置き換える |
| `start`・`end` | 整数  | `pattern` の代わりに、値を入れる範囲を先頭からのバイト位置で書く                              |
| `description` | 文字列 | 結果に出す、この箇所の名前                                                      |

### `get_job_status`

`resend_packet`・`bulk_send`・`call_vulcheck_helper` で送ったパケットの、送った数と応答が返った数を見ます。

|  パラメータ   |  型  | 既定 |                    意味                    |
|----------|-----|----|------------------------------------------|
| `job_id` | 文字列 | なし | 送ったツールが返した `job_id`。書かなければ、すべてのジョブの一覧を返す |

結果の `status` は次のどれかです。

|           値           |       意味       |
|-----------------------|----------------|
| `created`             | まだ送っていない       |
| `requests_sent`       | すべて送り、応答を待っている |
| `receiving_responses` | 応答が返り始めた       |
| `completed`           | すべての応答が返った     |

### 書き換えの書き方

`resend_packet` と `bulk_send` の `modifications` の各要素は、`type` で種類を選びます。

|     `type`      |          使うキー           |                     すること                      |
|-----------------|-------------------------|-----------------------------------------------|
| `regex_replace` | `pattern`・`replacement` | パケットの中で `pattern` に合う箇所を `replacement` に置き換える |
| `header_add`    | `name`・`value`          | ヘッダーを足す                                       |
| `header_modify` | `name`・`value`          | 同じ名前のヘッダーの値を変える                               |

`replacement`・`value` には、送るたびに変わる値を入れる変数を書けます。

|       変数        |        入る値        |
|-----------------|-------------------|
| `{{index}}`     | 何回目の送信か（1から）      |
| `{{timestamp}}` | Unix 時間（秒）        |
| `{{random}}`    | 英数字8文字            |
| `{{uuid}}`      | UUID              |
| `{{datetime}}`  | ISO 8601 の日時（UTC） |

たとえば、セッション ID を送るたびに変えて20回送るときは次のように渡します。

```json
{
  "packet_id": 123,
  "count": 20,
  "interval_ms": 100,
  "modifications": [
    {
      "type": "regex_replace",
      "pattern": "sessionId=\\w+",
      "replacement": "sessionId=test_{{index}}"
    }
  ]
}
```

