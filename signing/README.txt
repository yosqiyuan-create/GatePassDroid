GatePassDroid 署名キー（固定。毎回同じ物を使う）

file   : signing/gatepassdroid.keystore (PKCS12)
alias  : gatepassdroid
pass   : signing/keystore.properties に記載
SHA-256: 46:AB:B6:12:76:04:76:96:DD:D3:CF:32:FF:B8:AD:82:DF:D6:21:76:D3:79:3A:6B:2A:B4:6B:C7:03:3A:67:CC
         （証明書の指紋。ビルドの時にこの値と同じか確かめます）

このキーを替えたり消したりしないでください。キーが変わると上書き更新できなくなり、
入れ直す時にゲートパスに保存した一覧が消えます。
キーの材料（このフォルダのファイルの中身・パスワード）をチャットや公開の場所に貼らないでください。
