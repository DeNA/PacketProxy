# PacketProxy MCP サーバーの使い方

## 概要

MCP サーバーの拡張を有効にすると、Claude Desktop・Claude Code などの MCP クライアントから、PacketProxy の履歴を読む・パケットを再送する・設定を読み書きする、といった操作ができます。
AI エージェントに脆弱性診断の作業を手伝わせるときに、GUI を人が操作しなくても済むようにするためのものです。

MCP クライアントは、同梱のブリッジ `scripts/mcp-http-bridge.js` を通して PacketProxy につなぎます。
ブリッジは、MCP クライアントから標準入出力で受けた要求を、PacketProxy の `http://localhost:8765/mcp` へ送ります。

使えるツールとそのパラメータは [MCP サーバーのツール一覧](mcp-server-tools.md) にあります。

## 必要なもの

- PacketProxy
- Node.js 14 以降（ブリッジを動かすため。npm のパッケージは要りません）
- MCP クライアント（Claude Desktop・Claude Code など）

## 設定

PacketProxy を起動してから、次の順に進めます。

1. Options タブの Extensions の表で、MCP Server の行の Enabled にチェックを入れます。
2. Extensions タブに MCP Server のタブが現れるので、開いて Start Server を押します。
3. Options タブの Import/Export configs (Experimental) で、Enabled にチェックを入れます。
4. 同じ欄の AccessToken に出た文字列を控えます。

AccessToken は、すべてのツールの呼び出しで確かめられます。
MCP サーバーは、同じマシンからの要求だけを受け付けます。ブラウザで開いたページからの要求（`Origin` ヘッダー付き）も断ります。
`get_config`・`update_config`・`restore_config` は Import/Export configs の機能を使うので、Enabled を外すと動きません。

続けて、使う MCP クライアントにブリッジを登録します。

### Claude Desktop

設定ファイル `~/Library/Application Support/Claude/claude_desktop_config.json`（macOS の場合）の `mcpServers` に、次のように足します。
`/path/to/PacketProxy` は手元のリポジトリの場所に、`<アクセストークン>` は控えた AccessToken に置き換えます。

```json
{
  "mcpServers": {
    "packetproxy": {
      "command": "node",
      "args": ["/path/to/PacketProxy/scripts/mcp-http-bridge.js"],
      "env": {
        "PACKETPROXY_ACCESS_TOKEN": "<アクセストークン>"
      }
    }
  }
}
```

保存したら、Claude Desktop を終了して起動し直します。

### Claude Code

次のコマンドで登録します。

```bash
claude mcp add --env PACKETPROXY_ACCESS_TOKEN=<アクセストークン> packetproxy \
  -- node /path/to/PacketProxy/scripts/mcp-http-bridge.js
```

## 動いたかを確かめる

MCP クライアントで次のように頼み、パケットの一覧が返れば使えています。

```text
PacketProxy の履歴を5件取得してください
```

MCP クライアントを通さずに PacketProxy 側だけを確かめるときは、ツールの一覧を取ります。

```bash
curl -X POST http://localhost:8765/mcp \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc": "2.0", "method": "tools/list", "id": 1}'
```

`get_history` などのツール名が並んだ JSON が返れば、PacketProxy 側は動いています。

## ブリッジの環境変数

|             名前             |                                    意味                                     |
|----------------------------|---------------------------------------------------------------------------|
| `PACKETPROXY_ACCESS_TOKEN` | AccessToken。ツールの呼び出しに自動で付けます。設定しないときは、呼び出しのたびに `access_token` パラメータで渡します。 |
| `MCP_DEBUG`                | `true` にすると、ブリッジの動きを標準エラー出力に書きます。                                         |

ブリッジは同時に1つしか起動できません。
2つ目を起動すると `Another instance is already running` と出て終わります。

## うまく動かないとき

### ツールが1つも出てこない

- MCP Server のタブで Start Server を押したかを確かめます。押すと、タブのログに `MCP Server started` と出ます。
- MCP クライアントの設定で、ブリッジのパスが正しいかを確かめます。
- 設定を変えたあと、MCP クライアントを起動し直したかを確かめます。

### `Invalid access token` と返る

ブリッジに渡した AccessToken が、PacketProxy のものと違います。
Import/Export configs の AccessToken を控え直し、`PACKETPROXY_ACCESS_TOKEN` を書き換えます。
Regenerate を押すと AccessToken は作り直されるので、押したあとも書き換えが要ります。

### `access_token is empty` と返る

AccessToken が渡っていません。
ブリッジの環境変数 `PACKETPROXY_ACCESS_TOKEN` を設定するか、呼び出しの `access_token` パラメータに AccessToken を書きます。

### `Access token not configured` と返る

Import/Export configs の Enabled にチェックが入っていません。

### `ECONNREFUSED` と返る

ブリッジが PacketProxy の MCP サーバーにつながっていません。
Start Server を押したか、ポート 8765 をほかのプログラムが使っていないかを確かめます。

```bash
lsof -i :8765
```

