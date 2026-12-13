# Xime-lite（曦码精简离线版）

基于 [Xime](https://github.com/ximeiorg/Xime) 的 `v3.6.0-alpha.6` 改出的**纯离线精简版安卓输入法**。源码即本仓库根目录，`app/` 是主模块。

- 当前版本：**3.7.2-lite**（`versionName 3.7.2-lite` / `versionCode 20261218`）
- 包名：`com.shurufa.ximelite`，应用名「输入法」
- 架构：仅 `arm64-v8a`；minSdk 28 / targetSdk 35 / compileSdk 37
- 安装包：[Releases](https://github.com/lhj3432/Xime-lite/releases)（R8 混淆 + 资源优化，V2 签名）

---

## 与原版的差异

**词库**

支持的词库文件类型见 [dict/README.md](./dict/README.md)。

- 默认词库导出格式为 txt，简单易维护
- 额外支持其它主流输入法的词库文件导入（QQ 拼音、搜狗、百度、微软、Fcitx5/libime 等）
- 导入时选择要挂载的方案，导入后自动生成派生词库，不改动原方案的词典文件
- 大词库解析全链路流式（临时文件 + mmap + 64 位指纹去重），内存不足时给提示而不是崩溃

**备份与恢复**

- **备份全部数据**：rime 配置、方案本体与资源、自造词快照打成 zip 写入系统「下载」目录
- **备份词库**：把三类词条合并成**一个**文本词库写入系统「下载」目录，可直接在「词库管理 → 导入词库」重新导入
  - 导入词库（`rime/xime_import_*.dict.yaml`，逐本流式读）
  - 用户词库（`rime/<词典名>.userdb`，经 JNI 遍历 leveldb；引擎未初始化时读 `sync/` 快照兜底）
  - 快捷短语（`rime/custom_phrase*.txt`，含按方案声明的变体）
  - 格式 `词<TAB>拼音<TAB>词频`，音节用 `'` 连接（`ni'hao`）；文件头注释写明生成时间与三类来源条数
- **恢复本机备份**：导入上面那份 zip，覆盖同名文件

**离线化**

- 移除全部联网能力：网络权限、在线词库/方案市场、模型下载、更新检查、无线导入、剪贴板云同步、远程模型索引
- 移除插件运行时与插件市场，不再加载任何 JS/Lua 插件

**功能精简**

- 输入方案只保留「简体拼音」与「拼音九键」
- 删除手写、五笔、笔画输入及相关模型、UI、设置
- 删除离线语音识别（STT）与 `RECORD_AUDIO` 权限
- 删除五个设置页：插件管理、智能联想、智能纠错、模型管理、语音转文本
- 删除智能联想整条链路（中文下一词预测）：MNN 推理与 `mnn_jni`、`:inference` 独立进程、`files/models` 模型、`libmnn_jni.so`（安装包 -2.5 MB）
- 英文前缀联想保留：`TrieAssociationEngine` + `assets/english_trie.bin`，不依赖模型
- 配色精简，仅保留少量内置主题

**键盘与面板**

- 符号面板有最近使用记录时默认落在「最近使用」页
- 最近使用可整理：**长按**某个符号只把它从记录里删除（不输入），右上角**清空**按钮一键清空并跳回第一组符号页
- 键盘偶发不显示：`service/KeyboardShowGuard.kt`（实体键盘判定 + 内容高度下限兜底），`onCreateInputView()` 失败返回 null 不缓存，可自愈
- MIUI 短语崩溃：`service/ImeTextGuards.kt` 屏蔽键盘内输入框的系统文本操作菜单，避免拉起不存在的 `com.miui.phrase.AddPhraseActivity` 导致进程被杀
- 编码注释不显示：`rime/BuiltinSchemeDefaults.kt` 按内容幂等改写方案文件，为 `pinyin_simp` 补 `spelling_hints` / `always_show_comments`，单字母音节也能显示编码；`page_size` 提到 20
- 九键可挂载自建词库：`ImportedDictManager` 改为按「主翻译器是否为 `script_translator`」判断，`t9_pinyin` 也能导入词库
- 快捷发送面板编辑后无法保存：修复 Compose `AndroidView.update` 每次重组把输入框重置回初值的问题，并让键盘回车键在表单态优先提交表单而不是发给宿主应用
- 日志不留空文件：应用与原生崩溃日志都改为首次真正落盘时才建文件

**设置与存储**

- 「关于 → 存储空间」按类目统计：方案与词库、方案编译缓存、剪贴板、日志、缓存、其他数据
- 统计改为**一次遍历** `files/`：原先每个类目各扫一遍再整体扫一遍，rime 这种大目录被重复统计两遍
- 清理真实生效：清空剪贴板后 `wal_checkpoint(TRUNCATE)` + `VACUUM` 真正缩回文件；清日志按活跃文件删，不再跨零点误删；返回该页自动重新统计
- 顶部卡片是**可清理占用**：只累加能就地清掉的类目（方案编译缓存、剪贴板、日志、缓存、已下载方案包、遗留模型文件），自动汇总，旁边给**一键清理**；方案与词库、其他数据（含数据库文件）不计入
- 「方案编译缓存」只统计/清理**失效部分**：已停用方案与已停用词库的产物、方案卸载后的孤儿产物、`rime/logs`；已启用方案、内置词库、用户词库、快捷短语的编译结果保留且不计入（否则「词库管理」会把已启用词库显示成「未编译」，重建代价也高）
- 剪贴板类目按**内容**统计（`SUM(LENGTH(text))` + 图片文件），数据库文件归「其他数据」：空历史显示 0，快捷发送与剪贴板同表也不互相污染；清空后 VACUUM 完再截断一次 WAL，占用不会反弹

---

## 更新日志

| 版本 | 内容 |
| --- | --- |
| 3.7.2-lite | 修「导入词库时只挂拼音九键必失败」：`translator/packs` 改写成行内列表，九键原生补丁不再把它判成畸形 YAML；顺带自愈历史损坏的 custom.yaml |
| 3.7.1-lite | 可清理范围收窄到「真正没用」的部分：已启用方案、内置词库、用户词库、快捷短语的编译结果不再计入也不清理，只清已停用/失效残留与日志；一键清理移到卡片右侧 |
| 3.7.0-lite | 存储空间页改「可清理占用」（自动汇总可清理项）+ 一键清理；修清理方案编译缓存后已导入词库被显示成「未编译」 |
| 3.6.9-lite | 修「存储空间 → 剪贴板历史」统计：改按内容大小计算，空历史不再显示非 0、增删快捷发送不再带偏数值；清空后二次截断 WAL，压缩不再让占用反弹 |
| 3.6.8-lite | 删除智能联想（MNN 推理、`:inference` 进程、模型文件、`libmnn_jni.so`，包体 -1.1 MB）；存储空间改单次遍历；导出不再打包空 `plugins/`；补齐 50 条兜底文案并加一致性单测（1024 例全绿） |
| 3.6.7-lite | 修复存储空间统计与清理：数据库路径算错导致总占用偏小、清空剪贴板不缩文件、清日志跨零点误删、去掉已废弃的插件类目 |
| 3.6.6-lite | 「备份词库」范围扩到导入词库 + 用户词库 + 快捷短语；符号面板最近使用支持长按删单条、一键清空 |
| 3.6.5-lite | 「立即备份」改名「备份全部数据」；新增「备份词库」；符号面板有记录时默认进「最近使用」 |
| 3.6.4-lite | 修复导入多个词库时报错（部署期 packs 被旧记录覆盖、librime 多 packs 音节集被搬空） |
| 3.6.3-lite | 修复导入较大词库闪退（流式解析，内存峰值大幅下降） |
| 3.6.2-lite | 源码移至仓库根目录；改名「输入法」、换包名；清理过期测试与部署报错 |
| 3.6.1-lite | 键盘不显示兜底、编码注释修复 |

---

## 目录说明

```
app/                    主模块（Kotlin + Compose + Rime/JNI）
lexicon-core/           词库解析
web/                    内置静态页面
docs/                   截图与文档资源
dict/                   词库格式说明与样本文件
```

---

## 构建

```bash
git submodule update --init --recursive

# 完整构建（需 NDK/CMake 编译 librime、MNN 等，耗时较长）
./gradlew :app:assembleRelease

# 已有预编译 so 时可跳过 CMake，出包更快
./gradlew :app:assembleRelease -PusePrebuiltNative

# 单元测试
./gradlew :app:testDebugUnitTest
```

环境：JDK 17、Android SDK（compileSdk 37 / targetSdk 35 / minSdk 28）、NDK `29.0.14206865`、CMake `3.22.1`。

签名使用 `app/keystore.properties`（可参考仓库内 `app/keystore.properties.example`），**不要把真实 keystore 与密码提交到仓库**。

## 子模块

`app/src/main/jni/` 下的 `MNN`（精简版不再编译，仅目录保留）、`librime`、`librime-lua`、`librime-lua-deps`、`librime-octagram`、`librime-predict`、`snappy` 均为 git submodule，见 `.gitmodules`。

---

## 许可

沿用上游 GPLv3。原项目版权归 Kingz Cheung 及 Xime 贡献者所有；「Xime」名称与标识不在 GPLv3 授权范围内，详见 `TRADEMARKS.md`。