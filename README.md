# 九十九里町片貝地区の津波避難シミュレーション

東京情報大学の卒業研究で制作した防災教育用の教材です。Minecraft Java Edition 26.3 で、海岸または片貝小学校から九十九里高等学校を目指し、避難後には上空から浸水の様子を観察できます。

**実際の避難判断・測量・工事には使用できません。** 地形や建物、津波の動きは簡略化しています。防災情報は[九十九里町ハザードマップ](https://kujukuri.sanshin-hazard-map.jp/)で確認してください。

## ワールドの入手

[Releases の添付ファイル](https://github.com/Zen0616/minecraft-tsunami-evacuation/releases)から **Katakai-World-26.3.zip** をダウンロードしてください。GitHubの「Download ZIP」や「Source code」にはワールドが含まれません。

- ワールドには操作ルームと[データパック](Katakai-Sky-Beacon-26.3.zip)を組み込んであります。
- 提供時のワールドはJava版1.21.4です。研究用に改変した配布版はJava版26.3で動作確認しました。統合版・教育版には対応していません。
- [提供元の説明文と利用条件](ENYO-WORLD.txt)を確認してください。改変の有無を問わず、再配布時はこの説明文を必ず添えてください。

## 津波MODの選び方

**卒論の実験を再現する場合は 1.0.1 を使います。** ゲームの `mods` には津波MODを1本だけ入れてください。2つの版では津波の進行時に地形を読み込む処理が異なります。

| 版 | 実行用ファイル | 用途 |
| --- | --- | --- |
| 実験使用版 1.0.1 | [tsunami-mod-1.0.1-mc26.3-window.jar](mods/tsunami-mod-1.0.1-mc26.3-window.jar) | 卒論の実験と同じ条件で体験する場合 |
| 共同研究者提供版 1.0.0 | [tsunami-mod-1.0.0.jar](mods/tsunami-mod-1.0.0.jar) | 共同研究者から受領した実装を確認する場合 |

## 保存用資料（共同研究者提供版 1.0.0）

実験使用版 1.0.1 のソースコードは収録していません。

| ファイル | 用途 |
| --- | --- |
| [TsunamiMod.java](source/TsunamiMod.java) | 共同研究者から受領した津波処理のソースコードです。 |
| [gradle.properties](source/gradle.properties) / [fabric.mod.json](source/fabric.mod.json) | Minecraft 26.3 用の設定を確認する資料です。 |

`source` 内の3ファイルは保存・閲覧用です。ゲームの `mods` に入れる必要はありません。ビルドに必要なファイル一式は含まれていません。

## 構成と導入

1. ワールドZIPを展開し、`level.dat` が直下にある `Katakai-Test` フォルダーを `saves` にコピーします。以前のワールドを上書きしないようにしてください。
2. 研究時の構成は Minecraft Java Edition 26.3、Fabric Loader 0.20.1、Fabric API 0.169.4+26.3 です。Fabric API は別途用意します。
3. 以前の津波MODがある場合はゲームの `mods` フォルダーから別の場所に移し、上の表から選んだJAR 1本と Fabric API を `mods` に入れます。
4. 同梱のデータパックをそのまま使用します。追加の導入は不要です。
5. ワールドを開いて /datapack list enabled で有効化を確認します。ロビーで開始地点・学年・ビーコン・時間・モードを選び、感圧板を踏みます。

## 確認例

海岸・中学年・ビーコンあり・早送り・本番を選択。5秒のカウントダウンと10秒の地震演出の後、計測開始から40秒で海岸に津波が発生するか確認します。片貝小学校周辺、コメリ付近の曲がり角、九十九里高等学校の位置関係を確認します。再試行には未使用のワールドのコピーを使います。


## 動作確認の範囲

2026年12月20日、プレイヤー記録を除いたワールドと実験使用版1.0.1で、ロビーでの設定、避難体験、上空観察、ロビーへの帰還を確認しました。配布時に説明文を追加し、その他のファイルが動作確認用原本と一致することを照合しました。共同研究者提供版1.0.0と他のPCでの動作は未確認です。

配布版のSHA-256は [SHA256SUMS.txt](SHA256SUMS.txt) に記載しています。ゲーム本体やFabric APIは同梱していません。

## 提供元と出典

ワールドデータ　提供・制作統括: 株式会社EN'YO／変換・制作: 福島学  
国土地理院のデータを加工して作成  
地図データ © OpenStreetMap contributors（ODbL 1.0）https://www.openstreetmap.org/copyright  
本データは Mojang および Microsoft の承認を得たものではなく、公式のものではありません。  
NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.

古賀然太が一部を改変（操作ルームの設置、コメリの外観修正、初期位置の調整等）。

Minecraft は Mojang Synergies AB の商標です。ワールドの提供に関する[お問い合わせ先は株式会社EN'YO](https://enyo-inc.com/contact-minecraft.html)です。
