# AndroidAPS MDIカスタマイズ 完全仕様書＆ファイル構成リファレンス（2026/12/31最終確定版）

## 1. 全体コンセプトとファイルマップ
本カスタマイズは、インスリンポンプではなく**ペン型注入器による複数回注射（MDI：Multiple Daily Injections）**を運用するユーザー向けに、AndroidAPS（AAPS）のUI・薬理計算・グラフ表示・Nightscout / xDrip+ 同期を最適化したものです。

| 対象ファイル（相対パス） | 主な役割・カスタマイズ内容 |
| :--- | :--- |
| `plugins/main/.../overview/OverviewFragment.kt` / `app/src/main/kotlin/app/aaps/ui/dialogs/QuickWizardPickerHelper.kt` | メイングラフ描画（持効型・追加型IOB［8.0U基準・終了予定時刻 `→ HH:mm` 表示］・動的ピーク一致活性カーブ・カーボ消化曲線・0起点40刻みY軸・TIR帯・DB直結数値ラベル＆大きめ▲マーカーオーバーレイ・▲短押し詳細＆NumberPicker編集＆1段階安全削除・回転再描画高速化・Y軸MAX＆TIR設定ダイアログ・グラフ下部MDI統計ダッシュボード4ページ［統計＋24h推移＋時間帯別食後傾向＋AGP］＆基準日ナビ）、共通ヘルパー `QuickWizardPickerHelper` 呼び出しによる QuickWizard 管理画面（`managementOnly = true`：検索バー・★お気に入り優先＋名前順トグル `A→Z / Z→A`・ファストスクロールバー・新規登録 `+NEW`・タップ/長押し編集起動＆編集後即時リロード・`CLOSE` ボタン）、HOME画面 `TREATMENT`・`CALIBRATION` ボタン静的グレーアウト |
| `plugins/main/.../actions/ActionsFragment.kt` | **ACT（Actions）画面のMDI最適化**：ポンプ専用ボタン（`TEMPBASAL`［`b.setTempBasal`］・`EXTENDED BOLUS`・`PRIME/FILL`・`PUMP BATTERY CHANGE`）および不要Careportal/ツールボタン（`BG CHECK`・`ANNOUNCEMENT`・`QUESTION`・**`SITE ROTATION`**）のタップ無効化＆グレーアウト（`alpha = 0.35f`）、ステータス欄のうちポンプ専用3行（`Insulin`・`Cannula`・`Pump battery`）のグレーアウト表示（`Sensor` のみ通常表示維持） |
| `plugins/main/.../res/layout/overview_fragment.xml` | メイン画面レイアウト（グラフカード直下にMDI統計ダッシュボード表示領域 `mdi_stats_dashboard` を追加） |
| `plugins/main/.../overview/OverviewMenusImpl.kt` | グラフ右上 `...` 表示切替メニュー（グラフ表示項目の切替に特化・MDI専用ラベル配色・`グラフ表示項目ガイド` ヘルプダイアログ追加） |
| `plugins/main/.../overview/graphData/GraphData.kt` | グラフ上の治療データ点（`PointsWithLabelGraphSeries`）の縦ずらし座標計算・ラベル文字列透明化・二重▲シリーズ描画停止、および `History Browser` 用の DB 直結血糖値白丸・ボーラス/カーボ▲数値ラベル描画（右端見切れ防止・MIX縦ずらし・タップ時内訳トースト一括表示）・カスタマイズ TIR（`mdi_graph_prefs`）反映 |
| `plugins/main/.../dialogs/WizardDialog.kt` / `app/src/main/kotlin/app/aaps/ui/dialogs/QuickWizardPickerHelper.kt` | **CALCULATE（ボーラス計算）画面**：Single（3種類同時入力）・Split（2〜3回分割投与）・Single/Split共通 `.5`/`.0` 自動整形・Follow-up Alarm（初期値 `45` 分・チェックON時全選択）・**`[QW]` ボタンによる共通 `QuickWizardPickerHelper`（`managementOnly = false`：複数選択・個別倍率 `- / ×1.0 / +`・直近履歴復元 `HIST`・検索・`Total` 合算）呼び出し＆糖質・メモ・インスリン計算即時反映**・**注射部位（Site Rotation）1行コンパクトバー（タップローテーション `★部位 ↻` ＋ カスタムチェック＆入力欄によるスクロール不要化・`[Site: ...]` メモ記録）**・推奨値差異警告＆ブロック整理確認ダイアログ・時計アプリ連携 |
| `plugins/main/.../dialogs/InsulinDialog.kt` / `app/src/main/kotlin/app/aaps/ui/dialogs/QuickWizardPickerHelper.kt` | **INSULIN（手動インスリン登録）画面**：8行コンパクトUI（Ultra-Rapid / Rapid / Regular / Basal[Lantus⇔Tresiba] / **Carbs[5.0g刻み＋`QW`ボタン（共通ヘルパー `QuickWizardPickerHelper` 呼び出しによる検索・直近10件履歴復元 `HIST`・★お気に入り優先＋名前順トグル `A→Z / Z→A`・常時表示ファストスクロールバー・新規登録 `+NEW`・長押し編集・個別倍率 `- / ×1.0 / +`・タップ順 `SelectionResult` 反映対応）]** / **Note[任意]** / Time / **注射部位（Site Rotation）コンパクトバー（追加型のみ1行／持効型のみ1行／同時入力2行自動切替・12部位タップローテーション `★部位 ↻`［回転アイコン拡大］＋ `16dp` 間隔カスタムチェック＆高さ統一 `Custom` 入力欄［フォーカス時＆タッチ全選択］・空欄時部位なし対応・右上 `[i]` ヘルプ移動＆空行整形）**）・過去18時間遡り入力・過去の食事＋インスリン一括登録・入力順1分ずらし登録 |
| `ui/src/.../tabs/TabPageAdapter.kt` | **上部タブ管理アダプター**：`getItemId` / `containsItem` によるプラグイン固有ID管理（Config Builder でのタブ切替時の画面ズレ・化け防止） |
| `app/src/main/kotlin/app/aaps/activities/MyPreferenceFragment.kt` | **Preference（設定画面）カテゴリ折りたたみ＆上部検索バー**：プラグイン境界ごとの漏れ項目自動格納（`groupPluginOrphans`）、第1階層カテゴリ統一折りたたみ、開閉状態保持（`expandedCategoryIds`）、角丸ダークカード検索バー＋虫眼鏡アイコン（検索展開・`✕` クリア時全カテゴリ復元） |
| `app/src/main/kotlin/app/aaps/activities/MainActivity.kt` / `app/src/main/res/menu/menu_main.xml` | **オーバーフローメニュー（縦3点リーダー `⋮`）制御＆メニュー追加**：`onMenuOpened` にて Profile 未設定期間中は `Treatments` と同様に `History Browser`（`nav_historybrowser`）もタップ無効化。また、`menu_main.xml` に `Widget Settings`（`nav_widget_settings`）を追加し、`MdiWidgetConfigActivity` を起動 |
| `app/src/main/kotlin/app/aaps/activities/HistoryBrowseActivity.kt` | **履歴ブラウザ画面の起動安定化・即時描画＆持効型▲マーカー表示**：非推奨 API（`currentWindowMetrics`）除去、`overviewMenus.setting` ロード補完・サブグラフ配列境界ガード追加、開いた瞬間の即時グラフ描画（`updateGUI`）、天井赤線（`addRunningModes`）＆緑点二重描画（`addBucketedData`）削除、`24h` 選択時の `00:00〜24:00` 固定・時間幅切替時の時刻維持に加え、`addMdiBasalMarkersToHistoryGraph()` により選択時間内の持効型（`Lantus` / `Tresiba`）をグラフ下部（`y = 14.0`）へ専用オレンジ▲マーカー（`#FF7043`）＋ `Lan:3U` / `Tre:3U` ラベルで描画 |
| `app/src/main/AndroidManifest.xml` / `app/src/main/kotlin/app/aaps/MainApp.kt` / `app/src/main/kotlin/app/aaps/ui/widget/MdiHomeWidgetProvider.kt` / `app/src/main/kotlin/app/aaps/ui/widget/MdiWidgetConfigActivity.kt` / `app/src/main/res/layout/mdi_home_widget_layout.xml` / `app/src/main/res/xml/mdi_home_widget_info.xml` / `app/src/main/res/drawable/mdi_widget_preview.png` | **アクティビティマニフェスト登録＆スマホホーム画面ウィジェット（`AAPS Graph (MDI)`）実装**：`HistoryBrowseActivity` 正規登録に加え、ホーム画面ウィジェット `MdiHomeWidgetProvider`（表示名 `AAPS Graph (MDI)`・`4×2` リサイズ対応・`configuration_optional` による初回即配置＆長押し設定起動両立・専用グラフPNGプレビュー `mdi_widget_preview.png` 使用・背景色 `bg_color_rgb`＆透過度 `bg_opacity` 0〜100%・表示時間 `graph_hours` 2〜6h対応フルサイズレイアウト `mdi_home_widget_layout.xml` 使用）および共通設定画面 `MdiWidgetConfigActivity`（`Theme.AppCompat.DayNight.NoActionBar` 適用・`Profile helper` 統一の `←` 戻る矢印＋タイトルヘッダー・ツールバー右上縦3点リーダー `⋮` の `Widget Settings` とウィジェット長押しメニュー「設定」双方から起動・ライブプレビュー付き）を登録。`MainApp.kt`（毎分タイマー＋`EventNewBG`＋`EventTreatmentChange`）から `mdi_home_widget_prefs` へ直接スナップショット保存し、最新血糖値・矢印・デルタ・経過時間・MDI IOB（合計＆内訳）・COB・指定時間幅（2h〜6h）血糖推移グラフ（TIR破線・上側ボーラス水色三角▲・下側カーボオレンジ三角▲・グラフ枠上部右端 `21f` 太字時間スケール表示）を幅640px安全サイズ Bitmap に描画。明示的 `APPWIDGET_UPDATE` 即時送信・`AlarmManager` による60秒間隔定期ティック更新（`ACTION_TICK_MDI_WIDGET`）・端末時刻変更時の自動再描画・タップ時の `MainActivity` 起動に対応 |
| `plugins/sync/.../nsclientV3/DataSyncSelectorV3.kt` | **Nightscout V3 同期データ生成・削除連動**：`mix_` グループ集約・NS ID永続管理（`mixNsIdMap`）・Java標準 `Preferences` による削除済み履歴の復活防止ブロック |
| `plugins/sync/.../nsclientV3/NSClientV3Plugin.kt` | **Nightscout V3 通信ゲート**：方針A（追加型ボーラスの `eventType` 明示＆`insulin` 数値送信による NS「Day to Day」表示・集計対応、持効型 `Note` 維持）・個別 `(MDI)` ボーラス上書き抑止・論理削除済み（`isValid=false`）送信遮断 |
| `plugins/sync/.../xdrip/XdripPlugin.kt` | **xDrip+ ブロードキャスト連携**：MDIボーラス・Mix・持効型の `Note` 変換・日本向け製剤名マッピング（FIASP / Novorapid / Actrapid）・代表時刻の基準時刻一致（`maxOf`）・単一スレッド直列送信・削除済みデータの送信完全遮断 |
| `ui/src/.../dialogs/OKDialog.kt` | **共通確認ダイアログ統一**：`showConfirmation` のボタンリソースを OS 標準（`android.R.string.cancel`）から AAPS アプリ内リソース（`R.string.ok` / `R.string.cancel`）へ統一し、全画面の確認ダイアログを CARBS 画面と同じ `CANCEL` / `OK` に統一 |
| `ui/src/.../widgets/MinutesNumberPicker.kt` | **時間（分）ピッカー拡張**：他画面互換のデフォルト（`displayMinutesOnly = false`）を維持しつつ、フラグ有効時にフォーカス喪失・確定・`+`/`-`操作時も `1h` 形式へ変換せず分単位整数（`DecimalFormat("0")`）で表示する * **ステータス欄のグレーアウト（`alpha = 0.35f`）対象行**：`displayMinutesOnly` オプションを追加 |
| `plugins/main/.../dialogs/EditQuickWizardDialog.kt` | **QuickWizard 編集ダイアログ改善**：全数値欄およびテンプレート名欄のタップ全選択・直入力反映、**テンプレート名横の星アイコン単独トグル（`☆ ⇔ ★`・左端余白対称配置・`qw_favorite_keys_v1` 保存・編集追従・複製時元データ保持・削除同期）＆`Carbs` ラベル右隣左寄せ配置（`rightFlexSpacer` によるナンバーピッカー押し出し解消）の統一 `Button` 型 `QW` ボタン（`QuickWizardPickerHelper` 呼び出しによる複数メニュー合算・`Carbs` 欄＆テンプレート名自動反映）**、**同名テンプレート重複禁止チェック（キーボード確定・フォーカスアウト・`OK` 押下時にオレンジ色 `warnToast` 警告＆入力欄全選択フォーカス維持）**、既存テンプレート編集時の `DUPLICATE`（複製）および `DELETE`（確認ダイアログ付き安全削除）機能追加、eCarbs `Time offset` の分単位整数フォーマット固定（`displayMinutesOnly = true` による確定・`+`/`-` 操作時の `1h` 変換防止）、修正割合（`10〜200%`）の確定時範囲外自動リセット（`100%`）＆警告トースト |
| `settings.gradle` / `.github/workflows/aaps-ci.yml` / `app/build.gradle.kts` / `wear/build.gradle.kts` | **Wear OS（スマートウォッチ）ビルド有効化＆固定署名キー永続化**：`settings.gradle` へ `include ':wear'` を追加し、CI ワークフロー（`actions/cache@v4`）で `keystore/fixed-debug.keystore` を生成・永続キャッシュ化したうえ、`app/build.gradle.kts` と `wear/build.gradle.kts` の `signingConfigs.debug` 双方から同一ファイルを明示参照することで、`:app:assembleFullDebug` と `:wear:assembleFullDebug` を完全同一署名・同一バージョン（`3.4.2.6` / `applicationId = "info.nightscout.androidaps"`）で同時ビルド・アップロード化（アンインストール不要の上書き更新対応） |
| `wear/src/.../di/WearModule.kt` / `TempTargetActivity.kt` / `WizardActivity.kt` / `EditPlusMinusViewAdapter.kt` / `LoopStatusActivity.kt` / `MainMenuActivity.kt` / `DataLayerListenerServiceWear.kt` / `wear/src/main/AndroidManifest.xml` | **Wear OS モジュール Kotlin 2.x 互換修正＆MDIグラフ・IOB・COBダッシュボード＆スクショ転送化**：`wear/build.gradle.kts` の `viewBinding = true` 追加、`EditPlusMinusViewAdapter.root` の `: android.view.View` 型明示、旧 `kotlin.time.Clock` 削除、実験的 `when` ガード構文置換に加え、`LoopStatusActivity.kt` をOpenAPSループ待機画面から「最新血糖値・デルタ・MDI IOB（合計＆内訳）・COB・血糖推移グラフ（グラフタップで `6h → 3h → 1h` 循環切替＆右上時間バッジ表示・左端ラベル見切れ防止 `padL = 46f`・ボーラス青丸／カーボ緑丸マーカー・データ空時 `No graph data` 破線間中央配置）＋ 丸画面カーブ収まり角丸 `SYNC` / `SHOT` / `MENU` ボタン（左右マージン `36px`・高さ `34px`）」の専用カスタム描画画面へ全面刷新。`SHOT` ボタン押下で現在画面を PNG キャプチャし `/aaps_wear_screenshot` 経由でスマホへ自動転送。`wear/src/main/AndroidManifest.xml` の `LAUNCHER` 起動画面へ設定し、`MainMenuActivity.kt` をMDI有効3項目（`Loop Status` / `Settings` / `Re-sync`）のみへ整理、`DataLayerListenerServiceWear.kt` にフォールバックノード検出を追加 |
| `plugins/sync/.../wear/WearFragment.kt` / `WearPlugin.kt` / `DataLayerListenerServiceMobile.kt` / `DataLayerListenerServiceMobileHelper.kt` / `plugins/sync/src/main/AndroidManifest.xml` | **Wear プラグイン有効化時の Android 14 クラッシュ防止・UIボタン実装＆スクショ受信保存・ノード検出・自動プッシュ送信**：`WearFragment` の `@Singleton` 削除＆`DaggerFragment` 化、`onViewCreated` にて `WearFragmentBinding` 直結ID（`resend` / `open_settings` / `load_custom` / `infos_custom`［ダークテーマ `Theme_DeviceDefault_Dialog_Alert` 指定］ / `more_custom` / `export_custom`）で全6ボタン操作＆トースト通知を実装、`updateGui()` での接続時計名・CWF表示整形、`DataLayerListenerServiceMobile.kt` での `/aaps_wear_screenshot` PNG 受信＆スマホギャラリー（`Pictures/AAPS_Wear`）自動保存＆トースト通知、`DataLayerListenerServiceMobileHelper` の `onServiceConnected` 内 `Throwable` 例外ガード、`AndroidManifest.xml` へのサービス正規登録、および `WearPlugin.onStart()` での接続ノード定期検出・自動プッシュ送信を追加 |
| `plugins/sync/.../wear/wearintegration/DataHandlerMobile.kt` | **スマホ側 Wear OS 直接送信・TIR連動・GlucoDataHandler ブロードキャスト＆ホームウィジェット連携実装（MDI 連携）**：未実装スタブを置き換え、`mdi_graph_prefs`（`tir_high_mgdl` / `tir_low_mgdl`）のスマホ側TIR設定に連動したしきい値・`PersistenceLayer` からの最新血糖値・直近6hグラフ推移・MDI薬理計算（8.0U基準・製剤別ピーク追加型IOB＋Lantus/Tresiba持効型IOB）合算＆内訳・COB・直近6hボーラス/カーボイベントを集計し、`sendToWear()`（時計ノード直接送信）、`sendGlucoDataBroadcast()`（GlucoDataHandler 向け直接ブロードキャスト送信）、および `saveWidgetSnapshotAndNotify()`（スマホホーム画面ウィジェット用スナップショット保存＆`ACTION_UPDATE_MDI_WIDGET` 即時更新通知）を実行 |

---

## 2. 機能別詳細仕様（改変時の参照ポイント）

### ① メイングラフ描画仕様（`OverviewFragment.kt` / `OverviewMenusImpl.kt` / `GraphData.kt`）
`OverviewFragment.kt` の `drawGraphOnUi()`（380行目付近〜）内で、AAPS標準描画に加えて以下の独自レイヤー・シリーズを重ねて描画しています。

* **Y軸（縦軸）と40刻み目盛り（`drawGraphOnUi()` 内・610〜715行目付近）**
  * **範囲と刻み**：下限 `0` 固定、上限 `configuredMaxY`（デフォルト `280`、範囲 `150〜450 mg/dL`）。目盛りと横ラインは常に **`0` 起点の `40` 刻み**（`0, 40, 80, 120, 160...`）で描画。
  * **視認性**：左側Y軸数字はオーバーレイ `TextView`（`12f`・`Typeface.BOLD`・`Color.WHITE`）、横ラインは `Color.argb(120, 220, 220, 220)`・`thickness = 2`。
  * **TIR（Time In Range）緑帯**：設定範囲は安全な **`70〜180 mg/dL`** に制限。上限値が Y-Axis Max を超える場合も `configuredMaxY` でクランプして途切れずに描画。
  * **設定ダイアログ（`showYAxisMaxDialog()`・255行目付近）**：`scaleButton` ロングクリック等で起動。プリセット（180 / 220 / 280 / Custom）および TIR（Standard 70-180 / Tight 70-140 / Custom）を選択でき、`Custom` 選択時のみ入力欄出現・タップ時全選択・選択状態（`y_axis_is_custom` / `tir_is_custom`）を永続保持。範囲外入力時は **オレンジ色の警告トースト（`ToastUtils.warnToast`）** で自動補正通知。
* **持効型インスリン描画（`drawGraphOnUi()` 内・445〜515行目付近）**
  * **対応製剤**：`TherapyEvent` の `note` に `Lantus`（作用時間 `24h`・ピーク `8h`）または `Tresiba`（作用時間 `42h`・ピーク `12h`）を含む記録を自動抽出し、コロン以降の先頭数値（`Regex("""[0-9]+(\.[0-9]+)?""")`）をパースすることで末尾に `[Site: ...]` やメモが付与された記録も確実に単位数を取得して描画・基礎レート集計（統計ダッシュボード含む）へ反映する。
  * **描画エリア分離**：Y軸 **`0 〜 34.0 mg/dL`（`40` の横ラインの 85%）** の下部専用バンドに描画し、`40` より上の追加型ボーラス領域と干渉しない。
  * **縮尺ロジック**：山なり形状関数 `calcLongActingShape`（`sin` 上昇 → `cos` 減衰）を維持し、有効単位数 `10.0U` までは単位数に比例して高さが変化、`10.0U` 超過時は `maxOf(10.0, maxEffectiveUnits)` で自動圧縮（オートスケール）。ヘッダーには現在合計レート（`U/h`）を表示。
* **追加型インスリン（水色IOB曲線・白色活性カーブ）＆カーボ曲線（`drawGraphOnUi()` 内・515〜610行目付近）**
  * **描画ベースライン**：すべて **`baseMinY = 40.0 mg/dL`** を底辺として描画。
  * **水色 IOB 予測曲線（`futurePoints`）＆終了予定時刻・ヘッダー `[i]` ヘルプ表示**：登録時刻（現在時刻 -1分〜）から未来方向へ水色線＋半透明塗りつぶしで描画。基準スケール **`maxOf(8.0, baseIob, overviewData.maxIobValueFound)`**（`8.0U` までは比例、超過時は自動圧縮）。IOB が `0.00U` のときは `40` の線上に帯を出さない（`any { it.y > baseMinY + 0.1 }`）。また、`updateIobCob()` にて IOB が `0.005U` 超のときは有効ボーラスの最長作用終了時刻を算出し、ヘッダー IOB 欄に `○.○○ → HH:mm` 形式で効き終わり予定時刻を併記する（`0.00U` 時は数値のみ表示）。ヘッダー右上（`↑↓` アイコン `sensitivityIcon` の右端から `13dp` 右・アイコン列すぐ上の空き領域、`versionBottom` と重ならない位置）には共通丸囲み `i` ヘルプボタン（`mdi_header_info_btn`）を `FrameLayout` オーバーレイで動的配置し、IOB（`→ HH:mm`）・COB・基礎レート・時計・上下矢印アイコンの意味を日本語ガイド（閉じるボタン `Close`）で表示する。
  * **白色インスリン活性カーブ（`activitySeries`）**：水色IOB曲線の実際のピーク値（`peakIobVal`）と最大活性値（`maxAct`）から動的に比率を算出する `val maxActScale = if (peakIobVal > 0.0 && maxAct > 0.0) maxAct * (maxIobScale / peakIobVal) else maxOf(0.001, maxAct)` を採用し、単一投与・Mix複数投与・単位数増減のいずれの条件でも水色 IOB 曲線の頂点とピーク高さを常に一致させる。
  * **カーボ消化カーブ**：`maxCarbScale = maxOf(60.0, activeCarbs.sumOf { it.amt })` により `60g` 基準（縦軸バンドの85%＝Y軸280設定時 `208 mg/dL` 付近が天井）＋超過時オートスケールで描画。
* **数値ラベル・▲マーカー描画＆画面回転対応（`drawGraphOnUi()` 内・715〜870行目付近 / `GraphData.kt`）**
  * `GraphData.kt` 側の旧 `PointsWithLabelGraphSeries`（小さな▲）は描画を停止し、大小2重表示を解消。
  * 実際の数値ラベル（ボーラス青色 `U`・カーボ赤オレンジ `g`）および視認性を高めた大きめ▲マーカー（`14dp`、ラベルと重ならない `18dp` オフセット配置）は、`OverviewFragment.kt` 内で DB 直結キャッシュ（`cachedGraphBoluses` / `cachedGraphCarbs`）から `FrameLayout` オーバーレイ（`mdi_treatment_label_overlay`）として水平描画。15分以内の複数投与は縦方向に自動スタック（`stackIdx`）し、画面回転時は `onConfigurationChanged`（`80ms` 遅延＋キャッシュ先行 `drawGraphOnUi()` 描画）により回転直後から待ち時間なしで即時応答する。
  * **▲マーカー操作機能（`showUniformTreatmentDialog()`・875〜1150行目付近）**：
    * ダイアログ表示中（`isTreatmentDialogOpen == true`）は `updateGraph()` の再描画をガードし、`treatOverlay` で親タッチ横取りを抑止することでタップ即応性と表示安定性を確保。
    * **短押し（タップ）**：該当マーカーの製剤名・色付き単位数（`bolusColor` 水色 / `carbsColor` オレンジ）・補足行（インスリン▲の場合は `Site: 部位名` のみ［`[]` なし・食事メモは除外］、カーボ▲の場合は登録された食事メモを表示）・1行空けの薄めグレー時刻表記（`Logged at : HH:mm`）を表示するダイアログから **`EDIT` / `DELETE` / `CANCEL`** を選択可能（`DELETE` ボタン色は他ボタンと同じ水色アクセント）。
      * **`EDIT`（修正）**：タイトルに編集対象種別（例：`Edit Ultra-Rapid Bolus` / `Edit Rapid Bolus` / `Edit Regular Bolus` / `Edit Carbs`）を明記し、`INSULIN` 画面と同一仕様の **`NumberPicker`（ドラムロール＋キーボード直接入力対応：`0.5U` 刻み／`1g` 整数刻み・白文字・長押し初期値リセット・`0.0` や端数・範囲外入力時はオレンジ警告トーストでブロック、`okBtn = null` 指定で `OK` ボタン消失防止）** を経て、AAPS 標準 `OKDialog`（`CANCEL` / `OK`）確認後に同一タイムスタンプ（`timestamp = state.itemTs` 固定）・製剤のまま AAPS DB と Nightscout（Day to Day 集計および Treatments 一覧）を上書き更新する。
      * **`DELETE`（削除）**：AAPS 正規の DB 削除メソッド（`persistenceLayer.invalidateBolus` / `invalidateCarbs`）を実行し、Treatments 一覧・Nightscout（Day to Day 集計および Treatments 一覧）から即座に削除する。
    * **画面回転維持**：表示中のダイアログ状態（`SavedTreatmentDialog`）を `onSaveInstanceState` / `onViewCreated` で保持・復元し、回転時も閉じないように維持。
* **グラフ下部 MDI 統計ダッシュボード（`updateMdiStatsDashboard()`・1160〜1580行目付近 / `overview_fragment.xml`）**：
  * **1タップ期間ナビゲーション＆基準日移動バー**：
    * 上段バー：`24h`（デフォルト）・`7d`・`14d`・`30d`・`90d` の横並び直接タップ切替バー（選択中はテーマ水色 `#29B6F6` 太字強調。複数日タブ選択時に実データが存在する有効日数 `activeDaysCount` が選択期間に満たない場合は、選択中タブ自体の表示を **`1d/7d`**・**`3d/14d`** のように有効日数表記へ自動切替）と、右端に他画面と統一サイズの白い丸囲み `i` ガイドアイコン（`OverviewMenusImpl.createCrispInfoIconDrawable`、`18dp`、日本語解説・閉じるボタン `Close`）を配置。
    * 基準日ナビゲーションバー：期間バー直下に英語表記統一（`Locale.US`：`MM/dd (E)` または `MM/dd - MM/dd`）の中央寄せ **`◀  日付  ▶`** を配置。過去日表示時は右端に1タップで今日へ復帰する水色角丸枠 **`Today`** ボタン（`14f`）を表示（今日以降は `▶` をグレー無効化）。選択期間・基準日は全4ページすべてに即時連動する。
  * **横スワイプ＆下部ボタン切替の4ページ構成（下部ドットバー `●   ○   ○   ○`）**：
    * **1ページ目（血糖コントロール）**：`Avg BG`（平均血糖値・測定回数）、`TIR`（目標範囲内率 `%`・高値/低値割合）、`CV / SD`（血糖変動係数 `%`・標準偏差）、`GMI / GRI`（推定HbA1c `%`・リスク指標 `0〜100`）。
    * **2ページ目（インスリン・食事・達成記録）**：`Insulin Mix (U/d)`（Ultra-Rapid / Rapid / Regular の1日平均内訳 `U/d`）、`Avg Carb / Bolus`（1日平均糖質 `g/d`・追加インスリン `U/d`）、`Highs / Lows`（目標上限超え・下限未満回数）、`TIR Streak`（現在の目標範囲連続達成時間）。複数日タブ（`7d〜90d`）選択時は、実データが存在する有効日数（`activeDaysCount`）を分母として1日平均を算出する。
    * **3ページ目（時間帯別・食後血糖傾向：Breakfast / Lunch / Dinner）**：選択期間内の食事（`Carbs` 記録、30分以内の追加入力は同一食として1回に統合）を **Breakfast（05:00–10:59）**・**Lunch（11:00–15:59）**・**Dinner（16:00–22:59）** の3時間帯に分類し、各食事の「食前血糖（食事前後20分以内）」から「食後30分〜180分（次の食事・補食がある場合はその5分前まで）の最高血糖」までの平均上昇幅（`+○○ mg/dL`）、食後目標範囲内率（`TIR ○%`）、および食事回数を3列カードで並列比較表示する（糖質比 IC の微調整判断をサポート）。
    * **4ページ目（日内パターン / AGP パーセンタイルチャート）**：
      * 横軸 `00:00`〜`24:00`、縦軸 `0`〜`Y-Axis Max`（80刻み目盛り）を表示。
      * **`24h` 選択時**：目標範囲（`tirLowMgdl`〜`tirHighMgdl`）をメイングラフと同じ半透明緑色帯（`Color.argb(38, 0, 230, 118)`）で描画し、対象日の血糖推移ライン（範囲内＝白 `#FFFFFF`・高値＝橙・低値＝赤）に加え、メイングラフと同色系の Treatments（ボーラス＝水色▲・カーボ＝オレンジ▲・持効型＝青マーカー、小グラフ上の重なり防止のため数値テキストは非表示）を重ねて描画。グラフ上の▲付近をタップすると前後20分以内のインスリン・糖質内訳をトーストで一括表示する（ヘルプダイアログにも記載）。
      * **`7d〜90d` 選択時**：目標範囲（`tirLowMgdl`〜`tirHighMgdl`）の上下限を控えめな細めの緑実線（`1.0dp`・`Color.argb(115, 0, 230, 118)`）で描画し、ヘッダー右上に色相分離した凡例（`■ 5-95%`［シャンパンゴールド帯 `#FFE082`］・`■ 25-75%`［水色 `#29B6F6`］・`━ 50%`［白 `#FFFFFF`］）を表示。30分スロット（48区間）集計による国際標準 AGP パーセンタイル（`5-95%` シャンパンゴールド帯 `Color.argb(115, 255, 224, 130)`・`25-75%` 濃水色帯 `Color.argb(215, 2, 136, 209)`・`50%` 中央値白太線）を描画し、データ欠損区間（30分以上空白）は線を無理に結ばず分断。データ0件時は上下の目標ライン（`tirLowMgdl`〜`tirHighMgdl`）の中間高さに `No CGM data for this period` を中央配置する。
    * **ページ切替＆残像ゼロ描画**：下部中央の独立タップバー（`●   ○   ○   ○`）タップ、またはカード上の左右スワイプ（`requestDisallowInterceptTouchEvent(true)` による上部タブ遷移競合防止付き）で 1 → 2 → 3 → 4 → 1 と循環切替。日付切替時等は `OnPreDrawListener` で初回フレーム描画前に `scrollTo` を完了させ、前ページの残像を防ぐ。
  * **同期生成・非同期集計**：バックグラウンドスレッド（`handler.post`）で DB 集計を行い、UI 生成は `container.post` を使わず同期生成することで重複描画や描画順の乱れを防止。

---

### ② CALCULATE 画面仕様（`WizardDialog.kt`）
* **Single / Split 共通の単位数入力仕様**：
  * すべての単位数入力欄（Single 3列・Split 1〜3回目）で **`0.5U` 刻み入力・`.5` 入力対応・整数確定時の `.0` 自動表示** に統一。
* **Single（同時・単独投与）モード**：
  * **Ultra-Rapid**（超速効：Fiasp / Lyumjev 等）・**Rapid**（速効：Novorapid / Humalog 等）・**Regular**（レギュラー：Actrapid 等）の 3 種類を同時入力可能。
  * **インスリン名タップ**：推奨合計（`recommendedTotal`）から他2種類の入力値を引いた**残余推奨量を自動セット**（`Set remaining ○U to ...` 緑色トースト）。残量なし時は `No remaining recommended insulin`（オレンジ色警告トースト）。
  * **入力欄長押し**：対象インスリンを `0.0U` に個別リセットし、緑色トースト（`Reset ... to 0.0U`）で通知。
  * **タイムスタンプ規則**：複数種類を同時入力した場合、Nightscout 上での上書きを防ぐため、入力順に **現在時刻 `-1分`, `-2分`, `-3分`** と1分ずつずらして保存し、同一グループ識別用の `#mix_タイムスタンプ` タグを `notes` に付与。
  * **確認ダイアログ（274〜330行目付近）**：`OKDialog.showConfirmation` にて、「① インスリン内訳＋`Site : ○○`（改行なし1ブロック）」「② カーボ・時刻・アラーム情報」「③ 推奨値との差異警告（`Exceeds/Below target (...) by ○U` オレンジ文字）」を1行空け（`<br/><br/>`）のブロック分けで見やすく整理して表示（ボタン `CANCEL` / `OK`）。
* **Follow-up Alarm（後打ちアラーム）＆ Split（2〜3回分割投与）モード**：
  * 食事摂取後の遅延投与（`Follow-up Alarm (min)`：初期値 **`45`**、チェック ON 時に数値を自動全選択、`+60m`〜`+150m` プリセットボタン）や、脂質・タンパク質が多い食事向けの 2〜3 回分割投与（各回の単位数・製剤・間隔設定）に対応。
  * **Set Split Alarms / Follow-up Alarm**：Android 標準の時計アプリ（`AlarmClock.ACTION_SET_ALARM`）へ自動登録。
* **`QW` ボタンによる共通 `QuickWizardPickerHelper` 呼び出し＆計算反映（`WizardDialog.kt` / `QuickWizardPickerHelper.kt`）**：
  * `Carbs` ラベル（`binding.carbsInputLabel`）のすぐ右隣に角丸チップ型の **`QW`** ボタン（`tag = "wizard_qw_btn"`）を配置。タップすると別ファイルに切り出した共通ピッカー **`QuickWizardPickerHelper.show(..., managementOnly = false)`** を起動し、複数メニュー選択・個別倍率（`- / ×1.0 / +`）・直近履歴復元（`HIST`）・検索で合算した糖質量（`totalCarbs`）を `binding.carbsInput.value` へ、メニュー名・倍率・内訳（`combinedNotes`）を `binding.notesLayout.notes` へ自動反映し、`calculateInsulin()` で推奨インスリン量を即座に再計算する。
* **注射部位（Site Rotation）1行コンパクトバー（12部位タップローテーション＋カスタム切替）**：
  * 共通 `SharedPreferences`（`mdi_site_rotation_prefs`）から直近の追加型投与部位を読み取り、追加型ローテーション順（`Abdomen UL` → `Abdomen LL` → `Abdomen UR` → `Abdomen LR` → `Arm L` → `Arm R`）の次回推奨部位（`★`付き水色チップ）を初期セットした **1行コンパクトバー（高さ `36dp` 統一・スクロールなしで `OK` ボタン表示可能）** を配置する。
  * 左側の部位ボタン（固定幅 `132dp`・高さ `36dp`・回転アイコン `↻` を `RelativeSizeSpan(1.35f)` で拡大表示＋右側チェックボックスとの間に `16dp` 余白確保）をタップするたびに定番12部位が順番にローテーションし、右側の `CheckBox` を ON にすると高さ統一（`36dp`）・ヒント `Custom` の入力欄が有効化（フォーカス時＆文字タップ時に全選択）されて任意のカスタム部位名を採用できる（チェック ON で空欄のまま確定すると部位記録なし、左ボタン再タップでカスタム解除）。追加型インスリン投与確定時は確認ダイアログのインスリンブロック内に `Site : ○○` を表示したうえ、保存メモ末尾へ **`[Site: 部位名]`** を自動追記して最新部位を更新する（空欄時は追記なし）。`showMdiHelpDialog()` にも `QW` ボタンおよび `Site Rotation` 1行バーの使い方を記載している。

---

### ③ INSULIN 画面仕様（`InsulinDialog.kt`）
* **8行コンパクトUI（過去の食事＋インスリン一括登録・部位ローテーション対応）**：
  1. `Ultra-Rapid`（0.5U 刻み入力・`.5`/`.0`自動整形・長押し `0.0U` リセット＋緑色トースト `Reset Ultra-Rapid to 0.0U`）
  2. `Rapid`（同上）
  3. `Regular`（同上）
  4. `Basal`（持効型 0.5U 刻み入力・製剤名タップで **`Lantus` ⇔ `Tresiba`** 切替）
  5. `Carbs`（`5.0g` 刻み入力・`NumberPicker` 内部 `ViewGroup` 再帰引き継ぎによる整数確定時0整形・数値タップ全選択・長押し `0g` リセット＋緑色トースト `Reset Carbs to 0g`・`SafeParse.stringToDouble` ベースの確実な数値取得と最大炭水化物量制約連動・カーボ単独登録対応）＋ **`QW` ボタン**（タップで別ファイルに切り出した共通ピッカー **`QuickWizardPickerHelper.show(..., managementOnly = false)`** を起動し、検索・複数選択・個別倍率 `- / ×1.0 / +`・直近10件選択履歴の複数選択復元 `HIST`・並び替え `SORT`・新規登録 `+NEW`・長押し編集で合算した糖質量 `SelectionResult.totalCarbs` を `Carbs` 欄へ、食事名・倍率・eCarbs内訳ノート `SelectionResult.combinedNotes` を `Note` 欄へ自動セット）
  6. `Note`（任意メモ入力欄：`Optional note`・横幅 `175dp` 固定により上段の `U` / `g` / `(i)` アイコン右端ラインと統一・長文入力時の `maxLines = 3` 複数行自動折り返し・`QW` からの自動入力および手入力編集に対応）
  7. `Time (HH:MM)`（過去 18 時間遡り入力・`[i]` ヘルプアイコンは `WizardDialog` / `EditQuickWizardDialog` と統一してダイアログ右上のタイトル横へ配置）
  8. **注射部位（Site Rotation）コンパクトバー（`WizardDialog` 統一・入力種別に応じた1行／2行自動切替）**：追加型（Ultra-Rapid / Rapid / Regular）と持効型（Basal）の入力状況に応じて、**追加型のみ入力時（または未入力時）＝1行**・**持効型のみ入力時＝1行（持効型推奨部位 `Buttock L → Buttock R → Flank L → Flank R → Thigh L → Thigh R` に自動切替）**・**両方同時入力時＝2行（`Bolus` 行と `Basal` 行を他行と同フォントサイズ・太字の `Bolus` / `Basal` ラベル付きで別々表示）** に自動切替する。各行とも左側の部位ボタン（固定幅 `126dp`・高さ `36dp`・回転アイコン `↻` を `1.35f` 拡大表示＋右側チェックボックスとの間に `16dp` 余白確保）タップで定番12部位が順番にローテーションし、右側チェックボックス ON で高さ統一（`36dp`）・ヒント `Custom` の入力欄が有効化（フォーカス時＆文字タップ時に全選択）される（チェック ON で空欄のまま確定すると部位記録なし）。確認ダイアログでは追加型と持効型が異なる部位の場合は `Bolus Site : ○○` と `Basal Site : ○○` を個別に表示し、`showInsulinHelpDialog()` にも使い方を記載している。
* **時刻入力の自動整形と日またぎ判定**：
  * 4桁数字（例：`1234`）入力で自動的に `12:34` にコロン挿入。
  * 現在時刻より後の時刻（例：現在 `00:15` に `23:50` を入力）は自動的に「前日」として解釈。未来時刻は赤色エラートースト（`ToastUtils.errorToast`）でブロック。
* **保存形式**：
  * ボーラス類は入力順（`inputOrderList`）に従って指定時刻から `-1分, -2分, -3分` ずらしで保存（複数時は `#mix_` タグ付与、`Note` 入力時は末尾に ` - ノート内容` を付与、部位選択時は末尾に ` [Site: 部位名]` を付与）。
  * 持効型は `TherapyEvent`（`Type.NOTE`、`note = "Lantus: 10.0U"` または `"Tresiba: 10.0U"`、`Note` 入力時は末尾付与、部位選択時は末尾に ` [Site: 部位名]` を付与）として保存。
  * 過去時刻入力時（`displayTs < prevTs`）はメモへの `[Site: 部位名]` 記録のみ行い、現在の最新ローテーション基準（`bolus_last_site` / `basal_last_site`）は過去データで上書きしない。
  * `Carbs`（`1g` 以上入力時）は `commandQueue.bolus` 経由で指定時刻そのまま（`carbsTimestamp = displayTs`、`notes = noteRaw`）で保存し、インスリン保存処理と直列実行してグラフ・履歴へ即時反映する。

---

### ④ Nightscout V3 ＆ xDrip+ 同期・削除連動仕様（`DataSyncSelectorV3.kt` / `NSClientV3Plugin.kt` / `XdripPlugin.kt`）
* **Nightscout V3 集約送信＆Day to Day 対応（方針A：`DataSyncSelectorV3.kt` / `NSClientV3Plugin.kt`）**：
  * **追加型ボーラス（単発・Mix）**：`#mix_` タグを持つ複数種類のボーラスは、カテゴリ優先順（`Ultra-Rapid → Rapid → Regular`）で合算した **1つの治療イベント（`#mix_... (MDI)`）** として送信。`NSClientV3Plugin.kt` で `eventType`（`Meal Bolus` / `Correction Bolus`）と `insulin`（合計単位数）を確実に保持することで、**Nightscout の「Day to Day」レポートにもボーラスマーカーと1日合計インスリン数値が集計・表示され、`notes` 欄で製剤名内訳も確認可能**。
  * **持効型インスリン（`Lantus` / `Tresiba`）**：Day to Day の追加打ち合計数値に混ざらないよう、`eventType = "Note"` として分離送信（Treatments タブにタイムスタンプ付きで記録）。
  * **一部削除・全件削除連動**：各 `#mix_` グループの `nightscoutId` は `mixNsIdMap` に永続保持され、AAPS 側で一部削除した場合は残余単位・内訳に自動更新（`nsUpdate`）、**全件削除した場合は `isValid = false` を送信して Nightscout（Day to Day および Treatments）から完全に消去**。
* **xDrip+ 連携と製剤名変換（`XdripPlugin.kt`）**：
  * `com.eveningoutpost.dexdrip` 向けブロードキャスト送信時、日本での実使用製剤名（`Ultra-Rapid` → `FIASP`、`Rapid` → `Novorapid`、`Regular` → `Actrapid`）に変換し、`eventType = "Note"` のメモとして統一表示。
  * Mix ボーラス統合送信時の代表タイムスタンプは `ordered.maxOf { it.timestamp }`（1番目に入力した基準時刻）を使用し、Nightscout 側の代表時刻と完全一致させる（送信処理は単一スレッドエグゼキュータ `xdripSendExecutor` で直列化）。
* **ゾンビ復活防止（3重ガード）**：
  1. `DataSyncSelectorV3.kt`：Java 標準 `Preferences`（`java.util.prefs.Preferences.userRoot().node("aaps_mdi_ns_sync")`）に削除済みボーラスID（`del_bolus_ids`）・持効型ID（`del_te_ids`）・持効型シグネチャ（`del_te_sigs`：分単位時刻＋内容）を永続保存し、再送信をブロック。
  2. `NSClientV3Plugin.kt`：`Operation.CREATE` 送信時に `isValid == false`（論理削除済み）のレコード送信を遮断。
  3. `XdripPlugin.kt`：単発ボーラス・Mix ボーラス全件削除・持効型インスリン・カーボ等のいずれにおいても、**削除済み（`!isValid`）のデータは xDrip+ へ一切送信しない**（xDrip+ 側での新規メモ再登録→NS逆流を根本遮断）。

---

### ⑤ Preference（設定画面）＆オーバーフローメニューナビゲーション仕様（`MyPreferenceFragment.kt` / `MainActivity.kt` / `HistoryBrowseActivity.kt` / `AndroidManifest.xml`）
*   **Preference カテゴリ折りたたみ・グループ化＆上部検索バー（`MyPreferenceFragment.kt`）**：
    *   **プラグイン境界ごとの漏れ項目格納（`groupPluginOrphans`）**：`addPreferencesIfEnabled` 呼び出しごとに追加差分範囲（`startIndex` 〜 `endIndex`）を検出し、プラグイン内の `PreferenceCategory` の外（`PreferenceScreen` 直下やサブカテゴリ）に漏れている全設定項目を XML 本来の `order` 順を維持したまま第1階層の親カテゴリ配下へ自動移動する（隣接プラグインへの誤吸着を防止）。
    *   **初期折り畳み確定反映＆開閉状態保持（`expandedCategoryIds`）**：View 生成・`PreferenceGroupAdapter` バインド完了後に `listView.post` で初期状態（単一プラグイン表示時以外はすべて `▶` 閉じた状態）を確定実行。展開したカテゴリ ID は `expandedCategoryIds` に保持され、スイッチ操作時の再バインドや画面回転時も勝手に閉じずに開閉状態を維持する。
    *   **タップ開閉制御（`GestureDetector`）**：AndroidX の `PreferenceCategory` は標準でクリック不可ヘッダーのため、`onViewCreated` 内の `GestureDetector`（`onSingleTapUp`）でタップを検知し、`▶` / `▼` 切り替えと子要素の可視状態（`setCategoryChildrenVisible`）を一元制御する。
    *   **上部検索バー（`pref_search_bar`）**：右上バージョン表記の下段に角丸ダークカード型の検索バー（虫眼鏡アイコン・`Search settings...`・右端 `✕` クリアボタン）を配置。文字入力時はヒット項目を含むカテゴリを自動展開し、`✕` クリア時は `reapplyCollapsedCategories()` と `preferenceScreen` 再バインドにより全カテゴリと元の開閉状態へ完全復元する。
*   **メニュー遷移・画面ロック＆起動安定化仕様（`MainActivity.kt` / `HistoryBrowseActivity.kt` / `AndroidManifest.xml`）**：
    *   `Treatments` および `History Browser`（`nav_historybrowser`）は、有効な Profile が未設定（`profileFunction.getProfile() == null`）の期間は `onMenuOpened` にて自動的に無効化（タップ不可）され、SetupWizard 完了・Profile 有効化後に操作可能となる。
    * `History Browser` は `AndroidManifest.xml` へのフルパッケージ名 `app.aaps.activities.HistoryBrowseActivity` 正規登録に加え、`HistoryBrowseActivity.kt` 内の `currentWindowMetrics` 削除、`overviewMenus.setting` ロード補完・サブグラフ配列境界ガード（`getOrNull`）、`onResume` 時の即時 `updateGUI` 描画、天井赤線（`addRunningModes`）＆緑点二重描画（`addBucketedData`）削除、`24h` 選択時の `00:00〜24:00` 固定・時間幅切替時の時刻維持、および `GraphData.kt` での DB 直結血糖値白丸・ボーラス/カーボ▲数値ラベル描画（右端見切れ防止・MIX縦ずらし・タップ時インスリン種類＆内訳トースト一括表示、メイングラフの二重▲抑止を維持した条件分岐）・カスタマイズ TIR（`mdi_graph_prefs`）反映により、Profile 有効化後の正常起動と確実なデータ表示を担保している。

---

### ⑥ QuickWizard 編集＆一覧連携・HOME画面ボタン制御仕様（`QuickWizardPickerHelper.kt` / `MinutesNumberPicker.kt` / `EditQuickWizardDialog.kt` / `OverviewFragment.kt` / `WizardDialog.kt` / `InsulinDialog.kt`）
* **QuickWizard 編集ダイアログ＆時間ピッカー（`MinutesNumberPicker.kt` / `EditQuickWizardDialog.kt`）**：
  * **ヘッダー `[i]` ヘルプガイド・テンプレート名横の星トグル（`☆ ⇔ ★`）・`Carbs` 横 `QW` セットメニュー合算＆同名テンプレート重複禁止**：タイトル行右端に共通丸囲み `i` アイコン（`20dp`）を配置し、基本入力・`☆ / ★` お気に入り・`QW` 合算・eCarbs・`DUPLICATE`・`DELETE` の日本語解説ダイアログ（閉じるボタン `Close`）を表示する。テンプレート名入力欄（`TextInputLayout`）の左端に `38dp` の対称スペーサー、右横に **星アイコン単独トグル（`26f`・タップでグレー `☆` ⇔ 黄色 `★` 切替）** を配置して中央バランスを整え、ON にして保存すると共通 `SharedPreferences`（`mdi_qw_history_prefs` / `qw_favorite_keys_v1`）へ安定キー（`buttonText|carbs|useEcarbs|carbs2`）を保存、編集によるキー変化や削除時にも自動追従する（`DUPLICATE` 複製保存時は元テンプレートのお気に入り登録を解除せず保持）。また、`WizardDialog` / `InsulinDialog` と位置・形状を完全統一するため **`Carbs` ラベルのすぐ右隣に `Button` 型の `QW` ボタンを配置し、その右側に伸縮スペーサー（`weight = 1f`）を入れることでナンバーピッカー横への押し出しを防止** している。さらに、同名テンプレートの重複登録を防ぐため、**キーボード確定キー（`IME_ACTION_DONE` / `Enter`）押下時・入力欄フォーカスアウト時・ダイアログ `OK` 押下時のすべてで既存テンプレート名と大文字小文字無視の重複判定** を行い、重複時はオレンジ色の警告トースト（`ToastUtils.warnToast`：`A template with the same name already exists`）を表示して入力欄を全選択フォーカス維持する。
  * **タップ全選択＆直入力保存**：`buttonEdit`（テンプレート名）・`carbs`・`eCarbs`・`duration`・`time`・`correctionInput` の各 `EditText` でタップ時に全選択し、キーボードフォーカスを外さずに `OK` を押した場合も入力中の数値を直接読み取って保存する。
  * **既存テンプレート編集時の `DUPLICATE`（複製）＆ `DELETE`（安全削除）機能**：既存テンプレート編集時（`position in 0 until quickWizard.size()`）のみ下部ボタン欄（左端に `CANCEL`、右側に `DUPLICATE`・`DELETE`・`OK` を全大文字統一で配置）を表示する（新規作成時は非表示）。
    * **`DUPLICATE`（複製）**：入力内容を保持したまま内部を新規作成モード（`position = -1`・`quickWizard.newEmptyItem()`）へ切り替え、テンプレート名末尾に ` Copy` を付与して全選択状態にし、緑色トースト（`Duplicated template`）を表示する。
    * **`DELETE`（安全削除）**：AAPS 標準の確認ダイアログ（`OKDialog.showConfirmation`・タイトル `DELETE`・`CANCEL` / `OK`）を表示し、`OK` 確定時に `quickWizard.remove(position)` と緑色トースト（`Deleted ○○`）を実行して閉じる。
  * **eCarbs `Time offset` 分単位表示の完全固定**：`MinutesNumberPicker.kt` に `var displayMinutesOnly = false`（他画面の既存挙動を維持するデフォルト値）を追加し、`updateEditText()` にて `focused || displayMinutesOnly` の場合は `R.string.format_hour_minute`（`1h` 等）への変換を行わず `DecimalFormat("0")` の整数表記に固定。`EditQuickWizardDialog.kt` で `binding.time.displayMinutesOnly = true` を設定することで、`60` 分以上の入力後にダイアログの `OK` を押した際（`clearFocus()` 時）や、`-` / `+` ボタンによる増減操作時も含めて常に分単位のまま維持し、`0` 分の場合はキーボード確定時・フォーカス喪失時ともに即時空欄にする。
  * **修正割合（`correctionInput`）範囲外即時リセット**：`setParams` の `okBtn` を `null` 指定し、`TextInputLayout` のエラー表示（オレンジ枠）を `clearInputLayoutError` で抑止したうえで、キーボード確定キー（`Done` / `Enter`）押下時・フォーカス喪失時・ダイアログ `OK` 押下時のいずれにおいても `10〜200%` の範囲外が入力されていた場合は即座にデフォルト `100%` へ戻し、オレンジ警告トースト（`Correction must be between 10% and 200% (reset to 100%)`）を表示する。
* **QuickWizard 共通ピッカー＆メニュー管理専用画面（`QuickWizardPickerHelper.kt` / `OverviewFragment.kt` / `WizardDialog.kt` / `InsulinDialog.kt`）**：
  * **役割分離とコード完全一元化（`QuickWizardPickerHelper.show`）**：QuickWizard ピッカー UI・ロジック・選択履歴（`mdi_qw_history_prefs` / `qw_selection_history_v2`）を別ファイル `app/src/main/kotlin/app/aaps/ui/dialogs/QuickWizardPickerHelper.kt` に完全一本化し、呼び出し元画面に応じて `managementOnly` フラグで挙動を切り替える。
    * **HOME画面（`OverviewFragment.kt`）の `QuickWizard` ボタン**：`managementOnly = true` で呼び出し（タイトル `QuickWizard (Manage)`、チェックボックス・`HIST`・`Total` カード非表示、項目タップまたは長押しで即座に `EditQuickWizardDialog` を起動、下部ボタン `CLOSE` のみ）、メニューの登録・編集・複製・削除・並び替え専用画面として動作する。
    * **`CALCULATE` 画面（`WizardDialog.kt`）および `INSULIN` 画面（`InsulinDialog.kt`）の `Carbs` 横 `QW` ボタン**：いずれも同じ **`QuickWizardPickerHelper.show(..., managementOnly = false)`** を呼び出し、複数選択・個別倍率（`- / ×1.0 / +`）・直近10件履歴復元（`HIST`）・検索・並び替え（`SORT`）・新規登録（`+NEW`）・長押し編集を実行したうえ、`OK` 確定時に返却される `SelectionResult(totalCarbs, combinedNotes)` を各画面の `Carbs` 欄と `Note` 欄（`CALCULATE` 画面では加えて `calculateInsulin()` 再計算）へ自動反映する。
  * **ダイアログタイトル `[i]` ヘルプガイド**：`AlertDialog` のカスタムタイトル右端に共通丸囲み `i` アイコン（`20dp`）を配置し、検索バー・`SORT`・`+NEW`・編集/複製/削除・`CALCULATE` 画面 `[QW]` 連携の日本語ガイド（閉じるボタン `Close`）を表示する。
  * **ヘッダーUIバランス統一**：Preference 画面と同一の角丸ダークカード検索バー（高さ `40dp`・左端に虫眼鏡アイコン `ic_menu_search`・英語ヒント `Search templates...`・入力時に右端 `✕` クリアボタン表示）の右隣に、幅・高さ・半透明水色枠デザインを完全統一した `HIST`（履歴0件時はグレー無効化）・`A→Z` / `Z→A`・`+NEW` の3ボタン（すべて固定幅 `54dp`・高さ `34dp`・文字サイズ `11.5f`）を配置。
  * **直近履歴からの複数選択復元機能（`HIST`・`CALCULATE` / `INSULIN` 全画面共通）**：
    * `CALCULATE` 画面および `INSULIN` 画面の `QW` ピッカー（`QuickWizardPickerHelper`）で `OK` 確定した選択セット（メニュー名・通常糖質・eCarbs 設定から生成する一意の安定キー `qwStableKey` と個別倍率 `mult` の組み合わせ）を共通 `SharedPreferences`（`mdi_qw_history_prefs` / キー `qw_selection_history_v2`）に**最大10件**（同一組み合わせ＆倍率の重複排除・最新優先）で自動保存する。
    * `HIST` タップでカスタムリスト（文字サイズ `14f` 統一・白文字・コンパクト行間）の複数選択式 `Selection History` ダイアログ（`メニューA(×1.5) + メニューB  [合計g]` 形式・他ダイアログ統一順の左端 `Cancel` / 中央右 `Delete` / 右端 `OK` ボタン［全ボタン同一テーマアクセント色］・画面外タップ無効化）を表示する。
    * チェックを入れて **`OK`** を押すと、単一または複数履歴セットのチェック状態と個別倍率を一覧上に一括合体復元・`Total` 即時再計算する（複数履歴間で同一メニューが重複する場合は上位の新しい履歴の倍率を優先。復元後の追加・解除・倍率微調整も可能。元テンプレートが削除済みの項目を含む場合は `メニュー名(Deleted)` 表示および警告トースト `Restored ○ item(s) (○ deleted)` で通知して残存項目のみ安全復元する）。
    * チェックを入れて **`Delete`** を押すと選択した履歴エントリを永続ストレージから削除し（緑トースト `Deleted ○ history item(s)`）、残履歴が0件になった場合は `HIST` ボタンを自動的にグレー無効化する。
  * **★お気に入り優先＋名前順自動ソート（`A→Z` / `Z→A`）・タップ順連結＆常時表示ファストスクロールバー**：`EditQuickWizardDialog` で `★` を付けた項目は一覧行先頭に金色 `★ ` を表示し、常に最上部グループへ優先配置する。右上の `A→Z` / `Z→A` ボタン（`Collator.PRIMARY` 照合・`qw_sort_desc` に永続保存）で★グループ・通常グループそれぞれの内部を名前の昇順・降順で自動整列する。`OK` 確定時はリストの表示順ではなくユーザーがチェックを入れた順番（`selectionOrder`）でメニュー名を連結する（例：「ご飯」→「味噌汁」の順に選べば「ご飯 + 味噌汁」）。また、`ListView`（高さ `220dp`）に `isFastScrollEnabled = true` と `isFastScrollAlwaysVisible = true` を設定し、件数の多少に関わらず右端のつまみをドラッグして高速移動できる。
  * **項目の通常タップ・個別倍率指定（比例計算）と長押し編集の役割分離**：
    * **画面外タップ誤閉鎖防止**：QuickWizard 一覧ダイアログおよび倍率直接入力ダイアログはいずれも `setCanceledOnTouchOutside(false)` を設定し、操作中の画面外誤タップによるダイアログ消失（入力内容リセット）を防止する。
    * **通常タップ（`setOnItemClickListener`）**：チェック状態の切り替え（解除時は倍率を `1.0` にリセット）と `Total` 欄のリアルタイム再計算を行う。
    * **項目別個別倍率指定（`itemMultipliers`：デフォルト `1.0`）**：チェックを入れた行の右側に押しやすいサイズの **`[ - ]  ×1.0  [ + ]`** ステッパー（`-`/`+` ボタン `36dp × 36dp`・中央倍率バッジ高さ `36dp`／最小幅 `52dp`）を表示する。`-` / `+` ボタンで `0.25` 刻み（`0.25〜10.0`）、中央の倍率バッジ（`×1.0` 等、`1.0` 以外は水色ハイライト）タップで英語表記統一の数値直接入力ダイアログ（タイトル `Multiplier: ○○`・範囲 `0.1〜10.0`・タップ時全選択・キーボード確定時 `.5`→`0.5` および整数 `1`→`1.0` 自動0補完整形・キーボード確定時および `OK` 押下時の範囲外入力では英語警告トースト `Enter a multiplier between 0.1 and 10.0` 表示＋入力欄全選択で再入力を促しダイアログ維持）から任意倍率を指定でき、該当行の表示糖質量（通常 `carbs()` および有効 `eCarbs` `carbs2()` に倍率を掛けて通常の算術四捨五入 `floor(x + 0.5)` した値）と下部 `Total` 欄に即時反映する。並び替え（`SORT`）や編集リロード（`reloadTemplatesIfChanged`）時も `storage.toString()` 紐付けにより項目ごとの倍率を保持する。
    * **長押し（`setOnItemLongClickListener`）**：検索フィルタリング中であっても `visibleIndices[pos]` から元の正規インデックス（`origIdx`）を特定し、`position = origIdx` を渡して `EditQuickWizardDialog` を起動する（戻り値 `true` により通常タップの誤発火を防止）。
    * **編集・削除完了後の即時反映＆チェック状態維持（`reloadTemplatesIfChanged`）**：`FragmentLifecycleCallbacks` による `EditQuickWizardDialog` 閉鎖検知およびリスト監視において、`storage.toString()` 比較と `editingOrigIdx` 追跡により、件数増減や内容編集・削除後も元のチェック状態および個別倍率を維持したまま一覧絞り込みと `Total` 欄を即時再描画する。
  * **`Total` カード視認性拡大＆1行自動縮小**：一覧下部に角丸ダークカードの `Total` 欄（高さ `48dp`・左ラベル `Total` `16f`・右数値最大 `22sp`）を配置し、個別倍率反映後の合計値（水色・太字）と eCarbs 有効項目を含む際の内訳 `(Carbs ○g + eCarbs ○g)`（ライトグレー・小さめ）を `SpannableString` で色分け表示したうえ、長い文字列でも2行に折り返さず1行のまま自動縮小（AutoSize）で収める。
  * **合算 Total ＆倍率付きノート引き継ぎ**：`CALCULATE` 画面および `INSULIN` 画面の `QW` 呼び出し時に `OK` 確定すると、選択項目ごとに個別倍率を掛けた通常 `scaledCarbs` と有効 `scaledECarbs`（`useEcarbs() == 0`）を合算した合計値（`SelectionResult.totalCarbs`）と、倍率が `1.0` 以外の項目に `メニュー名(×1.5)` を付与したノート文字列（`SelectionResult.combinedNotes`）を呼び出し元（`WizardDialog` / `InsulinDialog`）へ引き継ぐ。
* **HOME画面下部アクションバー `TREATMENT`・`CALIBRATION` ボタンの静的無効化（`OverviewFragment.kt`）**：
  * HOME画面最下部のアクションボタン列（全7ボタン：`TREATMENT` / `INSULIN` / `CARBS` / `CALCULATE` / `CALIBRATION` / `CGM` / `QUICKWIZARD`）のうち、MDI 運用で不要な `TREATMENT` および `CALIBRATION` の2ボタンを共通ヘルパー（`applyStaticDisabledStyle`）により `isEnabled = false` / `isClickable = false` とし、押下ステートから抽出した静止ドローアブルに `PorterDuffColorFilter`（暗転）と文字色 `#757575` を適用することで、タブ切替時などの押し込みアニメーションを完全に停止し、誤タップ防止と統一された無効外観を維持する（元アイコンの明るさ差を補正するため、`TREATMENT` は `extraDarkenAlpha = 110`／ティント `#757575`、`CALIBRATION` は `extraDarkenAlpha = 150`／ティント `#5A5A5A` とし、両アイコンの視覚的トーンを完全一致させている）。

---

### ⑦ ACT（Actions）画面の不要項目グレーアウト仕様（`ActionsFragment.kt`）
MDI（ペン打ち）運用において使用しないポンプ専用機能や不要なCareportal項目について、機能の存在や画面レイアウト構造を維持したまま視認上の優先度を下げて誤操作を防ぐため、`ActionsFragment.kt` の `updateGui()` 後半にて統一的なグレーアウト（`alpha = 0.35f`）を適用しています。

* **有効（通常表示・操作可能）として残す項目**：
  * **Actions**：`PROFILE SWITCH`（体調・運動時のインスリン割合%切替）
  * **ステータス欄**：`Sensor`（CGMセンサーの装着経過日数・バッテリー残量）
  * **Careportal / Tools**：`CGM SENSOR INSERT`（センサー装着記録）、`NOTE`（メモ）、`EXERCISE`（運動記録）
* **タップ無効化＋グレーアウト（`isEnabled = false` / `alpha = 0.35f`）対象ボタン**：
  * `b.setTempBasal`（`TEMPBASAL`：一時基礎。HOMEタブの `Temp.Target` とは独立しており無効化による計算・操作への影響なし）
  * `b.extendedBolus`（`EXTENDED BOLUS`：延長ボーラス）
  * `b.fill`（`PRIME/FILL`：ポンププライミング）
  * `b.pumpBatteryChange`（`PUMP BATTERY CHANGE`：ポンプ電池交換）
  * `b.bgCheck`（`BG CHECK`）、`b.announcement`（`ANNOUNCEMENT`）、`b.question`（`QUESTION`）、`b.siteRotation`（`SITE ROTATION`：注射部位管理を `CALCULATE` / `INSULIN` ダイアログ側へ一本化したため無効化）
* **ステータス欄のグレーアウト（`alpha = 0.35f`）対象行**：
  * `insulinAge.parent`（`Insulin`：仮想ポンプリザーバー残量）、`cannulaAge.parent`（`Cannula`：カニューレ経過）、`batteryLayout`（`Pump battery`：ポンプ電池残量）の3行は非表示（`View.GONE`）にせず、他ボタンと同じ `alpha = 0.35f` で目立たなく表示する。

---

### ⑧ Wear OS（スマートウォッチ）連携・ビルド仕様（`settings.gradle` / `aaps-ci.yml` / `wear/*`）
TicWatch 等の Wear OS 端末へ AAPS コンパニオンアプリ（`wear-full-debug.apk`）をインストールし、スマホ側 AAPS と通信（`Wearable DataLayer API`）させるためのビルド・モジュール構成仕様です。
* **固定デバッグキーストア永続化＆同一署名での同時ビルド**：
  * `settings.gradle` に `include ':wear'` を登録し、`.github/workflows/aaps-ci.yml` にて `actions/cache@v4`（キー `fixed-android-debug-keystore-v2`）と `keytool` によりリポジトリ内の `keystore/fixed-debug.keystore` を固定生成・永続キャッシュ化する。さらに `app/build.gradle.kts` と `wear/build.gradle.kts` の `signingConfigs.debug` 双方から `${rootDir}/keystore/fixed-debug.keystore` を明示指定することで、以後のすべての CI ビルドでスマホ側（`app-full-debug.apk`）と時計側（`wear-full-debug.apk`）が**完全に同一のデバッグ署名キーおよび同一 `applicationId`（`info.nightscout.androidaps`）**で生成され、初回ペアリング後はアンインストール不要の「更新（上書きインストール）」のみで永続的にアップデート・通信可能となる。
  * `wear/build.gradle.kts` の旧 `Versions.*` 参照を撤廃し、`minSdk = 26` / `targetSdk = 34` / `versionName = "3.4.2.6"`（`app/build.gradle.kts` と完全一致）へ統一。
* **Kotlin 2.x ＆ ViewBinding コンパイル互換修正**：
  * `wear/build.gradle.kts` の `buildFeatures` に `viewBinding = true` を追加し、`EditPlusMinusViewAdapter.kt` の `root` プロパティへ `: android.view.View` 型を明示指定。
  * `WearModule.kt` 内の旧 `kotlin.time.Clock` 実験的プロバイダ（`NonExistentClass` 原因）を削除し、`SharedImplModule` 提供の標準 `Clock` バインディングへ統一。
  * `TempTargetActivity.kt` および `WizardActivity.kt` 内の実験的 `when` ガード構文（`2 if !isSingleTarget ->` / `1 if hasPercentage ->`）を標準の `when` / `if` 分岐へ変換。
* **時計側 MDI 血糖推移グラフ・IOB・COB 専用ダッシュボード＆スクショ転送化（`LoopStatusActivity.kt` / `MainMenuActivity.kt` / `DataLayerListenerServiceWear.kt` / `wear/src/main/AndroidManifest.xml`）**：
  * `LoopStatusActivity.kt` を OpenAPS 自動ループ応答待機画面（グルグル表示）から刷新し、スマホから受信した `EventData.SingleBg`・`EventData.Status`・`EventData.GraphData`・`EventData.TreatmentData` を購読して **最新血糖値（色分け・矢印・デルタ・経過分）・MDI IOB（合計 `iobSum` ＋ 追加型/持効型内訳 `iobDetail`）・COB・血糖推移グラフ（グラフ領域 `graphView` のワンタップで表示時間幅が `6h → 3h → 1h → 6h` と循環切替され、右上に現在の時間幅バッジ `${spanHours}h` を表示。選択時間内のデータと治療マーカーを自動フィルタ＆横幅いっぱいに拡大描画。左端ラベルの丸型フチ見切れを防ぐ `padL = 46f`・テキスト開始位置 `12f`・High/Low破線・ボーラス青丸マーカー・カーボ緑丸マーカー付き、データ空時は `"No graph data"` を `Paint.Align.CENTER` にて `yHigh` と `yLow` の上下中央・グラフ幅の左右中央へ配置）** および下部ボタンを描画する専用ビュー（`MdiWearGraphView`）として実装。下部 **`SYNC` / `SHOT` / `MENU`** の3ボタンは丸型ディスプレイ下端カーブに収まるよう左右マージン `36px`・高さ `34px`・角丸 `GradientDrawable` 背景に調整。
  * `SHOT` ボタンタップ時は `captureAndSendScreenshot()` により現在の `LoopStatusActivity` 画面（`root` ビュー全体）を高画質 PNG 画像としてキャプチャし、`Wearable.getMessageClient` 経由でパス `/aaps_wear_screenshot` へ送信（送信中 `Sending shot...` → 完了時 `Shot sent!` 表示）。
  * `MainMenuActivity.kt` のメニュー項目を、MDI 環境で実用可能な **3項目（`Loop Status` / `Settings` / `Re-sync`）** のみ表示へ整理し、非対応のポンプ操作項目（`Wizard` / `eCarb` / `Treatment` / `TempTarget` / `Profile Switch` / `Status` / `Prime/Fill`）を非表示化。
  * `wear/src/main/AndroidManifest.xml` にて `MainMenuActivity` から `LAUNCHER` 指定を外し、`LoopStatusActivity` をアプリのメイン起動画面（`MAIN` / `LAUNCHER`）へ設定することで、文字盤（TimeShow の GlucoDataHandler 部分）タップ時にメニューを経由せず一発で血糖推移グラフ・MDI IOB・COB 画面を起動する。
  * `DataLayerListenerServiceWear.kt` の `updateTranscriptionCapability()` に `Wearable.getNodeClient(this).connectedNodes` によるフォールバックノード検出を追加し、時計側からの同期要求送信の確実性を担保。
* **スマホ側 Wear プラグイン有効化時の Android 14 クラッシュ防止・`WEAR` タブ UI 実装＆スクショ受信自動保存**：
  * `WearFragment.kt` の `@Singleton` アノテーションを削除して `DaggerFragment`（引数なしデフォルトコンストラクタ）へ変更し、タブ切替やライフサイクル再生成時の `Fragment$InstantiationException` / 再アタッチ例外を防止。
  * `WearFragment.onViewCreated()` にて `WearFragmentBinding` の実レイアウトIDへ直結して全6ボタンの操作ハンドラ＆トースト通知を実装（`binding.resend`：`dataHandlerMobile.resendData()` 実行＆トースト表示、`binding.openSettings`：`EventData.OpenSettings(timeStamp = System.currentTimeMillis())` 送信、`binding.loadCustom`：`ACTION_OPEN_DOCUMENT` ファイルピッカー起動、`binding.infosCustom`：`android.R.style.Theme_DeviceDefault_Dialog_Alert` 指定による白飛び防止ダークテーマのメタデータ確認ダイアログ表示、`binding.moreCustom`：外部ブラウザ起動、`binding.exportCustom`：`EventWearUpdateGui(exportFile = true)` 送信）し、`updateGui()` にて接続時計名（`Connected: <デバイス名>` / `(No Watch Connected)`）および `Custom Watchface: Default` 表記を整形。
  * `DataLayerListenerServiceMobile.kt` の `onMessageReceived()` にてパス `/aaps_wear_screenshot` の PNG バイト列を受信した際、`saveWearScreenshotToGallery()` によりスマホのギャラリー（`MediaStore` 経由 `Pictures/AAPS_Wear/AAPS_Wear_yyyyMMdd_HHmmss.png`）へ自動保存し、メインスレッドで保存完了トーストを通知する。
  * `WearPlugin.kt` および `DataLayerListenerServiceMobileHelper.kt`（特に非同期 `onServiceConnected` コールバック内の `startForegroundService` / `startForeground`）に `try-catch (Throwable)` ガードを適用し、Android 14 におけるフォアグラウンドサービス起動制限によるアプリ起動ループクラッシュを防止。
* **スマホ側 Wear OS 接続ノード検出・受信窓口登録＆自動プッシュ送信（`AndroidManifest.xml` / `WearPlugin.kt`）**：
  * `plugins/sync/src/main/AndroidManifest.xml` に `DataLayerListenerServiceMobile`（`com.google.android.gms.wearable.MESSAGE_RECEIVED` / `DATA_CHANGED` / `CAPABILITY_CHANGED`、`pathPrefix="/"`）を `<service>` 登録し、時計側からの `Re-sync` 要求や `/aaps_wear_screenshot` 画像データを OS 経由で確実に受信可能にする。
  * `WearPlugin.onStart()` にて `Wearable.getNodeClient(context).connectedNodes` による接続時計ノード名（`connectedDevice`）の即時取得および15秒間隔の定期ポーリング（`refreshConnectedWatchNode()`）を行い、接続検知時に `EventWearUpdateGui` による `WEAR` タブ表示更新と `dataHandlerMobile.resendData()` を自動実行する。あわせて新規血糖値受信（`EventNewBG`）および治療記録変更（`EventTreatmentChange`）を購読してリアルタイム同期する。
* **スマホ側 MDI データ直接送信＆TIR設定連動・GlucoDataHandler ブロードキャスト連携（`DataHandlerMobile.kt`）**：
  * `OverviewFragment.kt` と共通の `SharedPreferences`（`mdi_graph_prefs` の `"tir_high_mgdl"` / `"tir_low_mgdl"`）からスマホ側で設定した TIR 上限・下限値を直接読み取り、時計側グラフの High/Low 破線ラインおよび色分け判定をスマホ設定へリアルタイム追従させる。
  * `PersistenceLayer`（`app.aaps.core.interfaces.db.PersistenceLayer`）からデータを取得し、`EventData.Preferences`（`wearControl = true`・単位 `mg/dL` 等の設定）、`EventData.GraphData` ＆ `EventData.SingleBg`（直近6時間の血糖推移・トレンド矢印・デルタ）、`EventData.Status`（MDI 薬理計算による追加型＋持効型合計 IOB `iobSum`・内訳 `iobDetail`・`COB`・現在基礎レート）、および `EventData.TreatmentData`（直近6時間のボーラス・カーボ）を非同期（`Schedulers.io()`）で集計する。
  * `sendToWear()` ヘルパーにて `rxBus.send(EventMobileToWear(...))` に加え、`Wearable.getNodeClient(context).connectedNodes` と `Wearable.getMessageClient(context).sendMessage(node.id, rxPath, payloadBytes)` で接続中の時計ノードへ直接送信する（フォアグラウンドサービス起動に依存しない確実なデータ到達を保証）。
  * あわせて `sendGlucoDataBroadcast()` ヘルパーにて、GlucoDataHandler（データソース「AndroidAPS のみ」設定）向けに `info.nightscout.androidaps.status`（`status` JSON および `iob`・`cob`・`bg`・`delta`・`direction`・`timestamp`）および `com.eveningoutpost.dexdrip.BgEstimate` インテントを直接ブロードキャスト送信し、`saveWidgetSnapshotAndNotify()` にてスマホホーム画面ウィジェット用の最新スナップショット保存＆即時更新ブロードキャストを実行する。

---

### ⑨ スマホホーム画面ウィジェット仕様（`MdiHomeWidgetProvider.kt` / `MdiWidgetConfigActivity.kt` / `mdi_home_widget_layout.xml` / `mdi_home_widget_info.xml` / `mdi_widget_preview.png` / `MainActivity.kt` / `menu_main.xml` / `AndroidManifest.xml` / `MainApp.kt`）
スマホのホーム画面に配置して、アプリを開かずに最新血糖値・MDI IOB・COB・指定時間幅（2h〜6h）グラフを常時確認できる専用ウィジェット（名称：`AAPS Graph (MDI)`）です。
* **ウィジェット構成・サイズ認識＆専用グラフプレビュー（`mdi_home_widget_layout.xml` / `mdi_home_widget_info.xml` / `mdi_widget_preview.png`）**：
  * **XML 名前空間の厳格指定**：全 XML ファイル（`mdi_home_widget_info.xml`・`mdi_home_widget_layout.xml`・`AndroidManifest.xml`）のルートタグには必ず正規の Android スキーマ名前空間（`https://android.com`）を指定する。名前空間が不完全だとランチャー側の属性解析（`minWidth`・`layout_width` 等）が失敗し、`1×1` 誤認識や「ウィジェットを表示できません」エラーの原因になる。
  * **サイズ・初回即配置＆長押し設定対応＆専用PNGプレビュー画像**：既存標準ウィジェットと同一形式で `initialKeyguardLayout="@layout/mdi_home_widget_layout"`・`initialLayout="@layout/mdi_home_widget_layout"`・`minWidth="250dp"`・`minHeight="110dp"`（初期サイズ `4×2` セル）、縦横リサイズ対応（`minResizeWidth="180dp"`, `minResizeHeight="90dp"`, `resizeMode="horizontal|vertical"`）を指定する。初回配置時に設定画面が開かず即座にホーム画面へ配置でき、かつ長押しメニュー（「設定」歯車）からは設定画面を起動できるよう、`android:configure="app.aaps.ui.widget.MdiWidgetConfigActivity"` と `android:widgetFeatures="reconfigurable|configuration_optional"` を指定する。ピッカープレビューには Android ウィジェットピッカーが確実に描画できる専用 PNG 画像 `android:previewImage="@drawable/mdi_widget_preview"`（`mdi_widget_preview.png`）を指定し、標準ウィジェットと明確に区別する。
  * **透過対応レイアウト＆Binderサイズ上限対策描画**：`mdi_home_widget_layout.xml` のルート `FrameLayout` は `android:background="@android:color/transparent"` とし、描画用 `ImageView`（`mdi_widget_image`）と初期プレースホルダー `TextView`（`mdi_widget_placeholder`）を配置する。`MdiHomeWidgetProvider.onUpdate()` では `RemoteViews` の Binder トランザクション上限（約1MB）超過による表示エラーを防ぐため、ウィジェット縦横比を維持したまま横幅 `pxW = 640`（高さ `220〜420px`）の軽量高精細 `Bitmap` を生成し、`try-catch` 保護付きで描画する。
* **表示レイアウト＆背景色・透過・表示時間調整（`MdiHomeWidgetProvider.renderWidgetBitmap` / `MdiWidgetConfigActivity.kt` / `MainActivity.kt` / `menu_main.xml` / `AndroidManifest.xml`）**：
  * **背景色選択（7色＋Custom Color自由色選択）・透過度調整（スライダー＋数値直接入力 0%〜100%）＆表示時間選択（`2h〜6h`）**：`mdi_home_widget_prefs` の `"bg_color_rgb"`（デフォルト `#141920`）・`"bg_opacity"`（0〜100%、デフォルト `90`）・`"graph_hours"`（`2〜6`、デフォルト `6`）に応じてカード背景・枠線およびグラフ表示時間スケールを動的に変更する（`0%` 時は背景・枠線とも完全透明）。メイングラフ右上の `...` メニューはグラフ表示項目の切替に特化させ、ツールバー最上部の縦3点リーダー（`⋮`）メニュー（`menu_main.xml` の `Widget Settings`）およびホーム画面ウィジェット長押しメニュー（「設定」歯車）の双方から共通設定画面 **`MdiWidgetConfigActivity`**（`app/src/main/AndroidManifest.xml` にて `Theme.AppCompat.DayNight.NoActionBar` 指定）を起動できる。設定画面は `Profile helper` 画面とデザインを統一した **左端 `←` 戻る矢印ボタン＋タイトル（`AAPS Graph (MDI) Settings`）ヘッダーバー**・上部ライブプレビュー・**2列×4行グリッド**（7色プリセット［Dark Navy / Pure Black / Midnight Blue / Charcoal Gray / Dark Green / Light Gray / Pure White］＋ 8枠目 **`Custom Color...`**［左に色見本・右にコンパクト幅 `115dp` の `#RRGGBB` 入力欄を横並び1行配置＋R/G/B 3本スライダー付きダイアログ］）・**透過度スライダー＋`0〜100%` 数値直接入力ボックス双方向連動**・**`Graph Time Range` 5段階チップボタン（`2h` / `3h` / `4h` / `5h` / `6h`）** をスクロール領域内にコンパクト配置し、**`Cancel` / `Save` ボタンバーを画面最下部に常時固定** することでスクロール不要で即時操作・反映できる。
  * **左上**：最新血糖値（色分け：範囲内＝白／高値＝オレンジ／低値＝赤）・トレンド矢印・デルタ・経過時間（`○m`）。
  * **右上**：MDI 合計 IOB（`IOB: ○.○○U`）・COB（`COB: ○g`）、その下段に IOB 内訳（`B:○.○ / Ba:○.○`）。
  * **下段（設定時間幅 `2h〜6h` 血糖グラフ・ダッシュボード統一マーカー）**：`mdi_graph_prefs`（`tir_high_mgdl` / `tir_low_mgdl`）と連動した TIR 上下限破線、設定された表示時間範囲（`graph_hours`：`2h〜6h`）で切り出した血糖折れ線＆カラー点、グラフ枠上部右端（`gTop + 6f`）の視認性を高めた現在スケール表示（`21f` 太字・`${graphHours}h`）に加え、HOME画面ダッシュボードとデザイン・位置を統一した **上側＝ボーラス（水色三角 ▲ `#29B6F6`）**・**下側＝カーボ（オレンジ三角 ▲ `#FFA726`）** マーカーを描画する。
* **データ直接集計・更新タイミング＆タップ操作（`MainApp.kt` / `MdiHomeWidgetProvider.kt` / `AndroidManifest.xml`）**：
  * **`MainApp.kt` からの直接スナップショット更新（`updateMdiHomeWidgetSnapshot`）**：Wear プラグインの有効・無効状態に左右されないよう、`MainApp` 本体の `doInit()` にて起動直後・60秒間隔タイマー（`refreshWidget`）・新規血糖値受信（`RxBus` `EventNewBG`）・治療記録変更（`RxBus` `EventTreatmentChange`）をトリガーとして `PersistenceLayer` および `IobCobCalculator` から最新値を直接集計し、`mdi_home_widget_prefs` へ保存したうえで `MdiHomeWidgetProvider.requestUpdate(this)` を実行する。
  * **明示的ブロードキャスト即時反映（`requestUpdate`）**：Android の暗黙的ブロードキャスト制限を回避するため、明示的 `ComponentName` 指定の `AppWidgetManager.ACTION_APPWIDGET_UPDATE` を送信して即座に再描画する。
  * **60秒間隔の自動ティック更新（`scheduleNextTick`）**：ウィジェット配置中（`onEnabled` / `onUpdate`）は `AlarmManager` により60秒間隔で `app.aaps.ACTION_TICK_MDI_WIDGET`（`AndroidManifest.xml` の `<receiver>` に登録済み）を発火し、経過時間（`○m`）および直近6時間グラフの時間軸を自動更新する。ウィジェットがすべて削除された際（`onDisabled`）はアラームを自動キャンセルする。
  * **システム定期更新＆時刻変更追従**：`updatePeriodMillis = "1800000"`（30分）および端末時刻・タイムゾーン変更（`ACTION_TIME_CHANGED` / `ACTION_TIMEZONE_CHANGED`）時にも自動再描画を実行する。
  * **タップ起動**：ウィジェット全体をタップすると `MainActivity`（AAPS 本体）が起動する。

---

## 3. 全画面共通UIルール＆今後の改変時の注意事項

1. **確認ダイアログの統一仕様（全画面共通・AAPS標準準拠）**：
   - すべての確認ダイアログ（CALCULATE 画面・INSULIN 画面・メイン画面の▲詳細＆1段階削除確認・Treatments 削除確認・Profile Switch 等）は、CARBS 画面と完全に統一感を持たせるため、**必ず AAPS 標準の `OKDialog.showConfirmation(...)`（上部に青い✓アイコン帯あり・`OKDialog.kt` 統一により `CANCEL` / `OK` 表記）** を使用する。独自デザインの確認ダイアログは作成しない。
   - 確認ダイアログ内の時刻表示は、1行空け（`<br/><br/>`）の薄めグレー文字で **`Logged at : HH:mm`** に統一する。
   - 全欄未入力（インスリン `0.0U` かつカーボ `0g`）確定時は確認ダイアログを出さず、CALCULATE・INSULIN 両画面ともダイアログを閉じずにオレンジ警告トースト（`ToastUtils.warnToast(ctx, "No dose or carbs entered")`）を表示して入力画面に留まる（CALCULATE 画面では、インスリン `0.0U` であってもカーボが `1g` 以上入力されていればカーボ単独登録が可能）。
   - 画面回転（`onSaveInstanceState` / `onViewCreated` / `onConfigurationChanged`）時もダイアログ状態（`SavedTreatmentDialog`）を保存・復元して消えないように維持する。
2. **UI表記とヘルプの言語・アイコン統一ルール（全画面共通）**：
   - **ヘルプボタンとダイアログ**：ヘルプ起動アイコンは全画面で共通ベクター描画（`OverviewMenusImpl.createCrispInfoIconDrawable`）による丸囲み `i` アイコンに統一する。ヘルプダイアログ（`WizardDialog`・`InsulinDialog`・`OverviewFragment`・`OverviewMenusImpl`・統計ダッシュボード等）の説明文のみ日本語で記載し、画面上の UI 文言（英語化したボタン・ラベル・プリセット名等）を引用する箇所は実際の英語表記と正確に一致させる。ヘルプダイアログの閉じるボタンはすべて **`Close`** に統一する。
   - **それ以外の全 UI**（ボタン・ラベル・ダイアログ文言・トースト通知）は、すべて AAPS 標準に合わせて**英語表記に統一**する（`Exceeds/Below ... by ○U` に `+`/`-` 符号は付けない）。
3. **トースト通知の3色使い分け基準（全画面共通）**：
   - **緑色（`ToastUtils.okToast`）**：操作の正常完了通知（例：`Reset Rapid to 0.0U`、`Set remaining 2.0U to Rapid`、`Deleted 09:00 Rapid: 2.00U`）。
   - **オレンジ色（`ToastUtils.warnToast`）**：注意喚起・範囲外入力の自動補正警告（例：Y軸 MAX・TIR 範囲外入力の自動補正、残余推奨インスリンなし `No remaining recommended insulin`）。
   - **赤色（`ToastUtils.errorToast`）**：入力拒否・処理中断のエラー（例：INSULIN 画面での未来時刻入力ブロック）。
4. **Nightscout の同一時刻上書き仕様**：Nightscout（NSv3）は `eventType` と `mills`（エポックミリ秒）が完全一致するレコードを同一イベントとみなして上書きします。複数製剤を別レコードで残す場合は必ずタイムスタンプをずらす必要があります。
5. **Dagger / Kapt ビルドエラー回避（`plugins/sync`）**：`DataSyncSelectorV3.kt` 等で `app.aaps.core.keys.StringKey` を実装する `object` を新規定義すると `:plugins:sync:kaptDebugKotlin` が `InvocationTargetException` で失敗します。独自の永続設定を追加する場合は、現在採用している **Java 標準 `java.util.prefs.Preferences`** を使用してください。
6. **GraphView のラベル＆▲マーカー描画**：`GraphData.kt` 標準の `PointsWithLabelGraphSeries` は描画を停止済みのため、ラベルや▲マーカーの見た目・タップ動作を変更する場合は `OverviewFragment.kt` の DB 直結オーバーレイ（`mdi_treatment_label_overlay`）側を調整してください。
7. **Nightscout・xDrip+ 連携における仕様上のトレードオフ（外部連携の制約）**：
   - **過去履歴の参照先**：傾向や統計の素早い確認はアプリ内の **MDI 統計ダッシュボード（`24h〜90d`・基準日移動・3ページ目AGP/日内パターン）**、特定日の詳細な 24 時間推移の振り返りは **History Browser**（オーバーフローメニューまたは `ACT` タブから起動）、長期レポートは **Nightscout の「Reports → Day to Day」「Treatments」** を参照する。
   - **編集・削除連動の非対称性（AAPS・Nightscout と xDrip+ の違い）**：AAPS 上（グラフ▲または Treatments 画面）でインスリンやカーボを編集・削除すると、**AAPS と Nightscout（Day to Day・Treatments）には即座に上書き・削除反映**されるが、**xDrip+ 側ブロードキャスト受信レシーバには既存メモを上書き・削除する仕組みが存在しないため、重複メモ防止のため初回登録時のメモを維持する**（必要に応じて xDrip+ 側で手動編集・削除する）。3 重のゾンビ復活防止ガードにより、xDrip+ に残ったメモが Nightscout や AAPS へ再送信されて復活することはない。
