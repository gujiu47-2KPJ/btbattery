# BtBattery — 安卓通知栏显示蓝牙设备电量

[**中文**](README.md) | [English](README.en.md)

一个极简的 Android 应用：把手写笔、耳机、键盘、鼠标的电量做成**常驻通知**，图标按设备类型区分，电量直接画进图标里，
还会按最近的掉电速度估算**预计还能用多久** —— 通知栏直接看，不用打开界面。

为联想小新 Pad Pro GT（TB710FU / Android 16 / ZUXOS）开发和实测，`minSdk 30`，理论上适用于任何 Android 11+ 设备。

## 效果

```
无线设备电量 · 2 台
CIYINSO 100% · realme 100%
```

**默认是单条汇总模式**（`SINGLE_NOTIFICATION = true`）：所有设备挤进一条通知，只占**一个**状态栏图标。
展开后每台设备一行，图标取电量最低那台设备的形状。

单设备时会自动变成「设备名 + 具体电量」，如 `realme Buds T200` / `L 100% · R 100% · 仓 40%`。

> 联想手写笔的电量系统已自带显示（`com.lenovo.penservice`），所以默认跳过不重复显示，
> 见 `BatteryService.SKIP_PEN`。

### 音乐胶囊（灵动岛式）

正在播放音乐时，顶部胶囊自动切换成音乐形态，**和电量共用一个胶囊**：

- **收起**：封面 + 歌名（跑马灯滚动）+ 最低电量设备
- **展开**：大封面、歌名/歌手、进度条、当前歌词、上一首/播放暂停/下一首，设备电量做成小标签嵌在控制行右侧

技术路线：`NotificationListenerService` + `MediaSessionManager.getActiveSessions()` 拿 `MediaController`，
封面取 `METADATA_KEY_ALBUM_ART`，控制走 `TransportControls`。

歌词：按歌名去 `Music/lyrics/` 找同名 `.lrc`，解析时间轴按进度高亮。没找到就显示提示。

### 顶部电量胶囊（可选）

除了通知，还有一个**悬浮胶囊**：屏幕顶部一条，只显示**当前正在用的那副耳机**的电量（从系统 A2DP/SCO 输出匹配 MAC，
键鼠手柄不会混进来）。不占状态栏位、不受通知排序影响。

- 多台设备时**每 5.5 秒换一台**，切换是淡出→换字→淡入，不是硬切
- 多台设备时**每 5.5 秒换一台**，切换是淡出→换字→淡入，不是硬切
- **单击** → 展开卡片（音乐播放时是封面/歌名/进度/控制键）
- **长按** → 弹出**透明度 / 字号两行滑块**，实时调节胶囊底色浓淡（0–100%）和字号（8–20sp），松手保存，6 秒无操作或点面板外自动收起；告警红底不受影响
- **胶囊文字**（主界面「胶囊文字」卡片，和长按面板同步）：
  - **字体样式**（9 个芯片，两行 5+4）：默认 / 粗体 / 圆润 / 衬线 / 等宽 / 斜体 / **手写** / **窄体** / **自定义**
  - **自定义字体**：点「自定义」选一个 `.ttf / .otf / .ttc` 字体文件（拷进应用私有目录，重启后保留，缺字自动用系统字体补），胶囊文字换用该字体
  - **字号 = 只把文字左右拉宽**（`scaleX = 字号 / 11sp`），上下字高、胶囊高度不变，不会把胶囊撑高
  - **胶囊宽度随字号自适应**：文字放得下时胶囊按「字宽 + 左右留白」变宽、居中显示，不会贴边裁字
  - **超过上限改分段滚动**：文字比「屏宽 × 0.40」还宽时窗口封顶（最长约 2/5 屏宽，不会一路拉长挡屏幕），文字先停住看清开头 → 慢慢滑到结尾 → 停住 → 回到开头，循环往返
- **双击** → 收成侧边**悬浮球**，可随意拖动、位置记忆
- 胶囊本身**不会跳转到 App**（长按也不跳），要开 App 走通知或桌面图标
- 胶囊本身**不会跳转到 App**（长按也不跳），要开 App 走通知或桌面图标
- 小球里就是电量数字，颜色随电量走：**≤10% 红 → ≤20% 橙 → ≤40% 黄 → ≤70% 绿 → 更高深绿**
- **没有设备连接时胶囊和球一起消失**，扫描同时降到 5 分钟一轮，省电

### 低电量告警

任何一台设备掉到 **10% 及以下**，胶囊会弹出一句提示并变成红底：

```
⚠ realme 仅剩 8%
```

- 弹出时自动收起展开的卡片，整条胶囊只留这句话，8 秒后自动恢复
- 只在「刚跨过阈值」时弹一次；电量回到 10% 以上才会重新武装，不会反复刷屏
- 设备一直很低电也不会每轮扫描都弹
- 阈值默认 10%，应用内可调；**耳机可以单独设一档**（不设则跟随通用阈值）

### 外观

- 应用内跟随系统**深色模式**：主界面、卡片、趋势折线图、按钮在深色下自动切换配色，状态栏/导航栏同步变暗
- 音乐胶囊只对音乐类 App（网易云、QQ 音乐、酷狗、酷我、Spotify、YouTube Music、Apple Music、喜马拉雅等白名单）生效，游戏/视频等其他媒体会话不会把胶囊切成音乐形态

需要一次性授权「显示在其他应用的上层」（应用内点「开启顶部电量胶囊」会跳到系统设置）。
代码在 `Pill.java`，用的是 `TYPE_APPLICATION_OVERLAY`。

### 预计可用时间

`Estimate.java` 记录每台设备的电量变化（落在 SharedPreferences，重启不丢），用窗口内首尾两点的平均放电速率倒推：

- 卡片里显示 `预计可用 4 小时 20 分 · 耗电 8.2%/小时`
- 通知栏显示 `realme Buds T200 / 78%　约 4 小时 20 分`
- 充电中、几乎不掉电（< 0.4%/小时）、样本不足这几种情况分别有对应文案，不会瞎报数字

电量是整数百分比、几分钟才掉 1%，所以**至少要有 5 分钟跨度**才出结果；刚装上那几分钟会显示
「正在采集耗电数据」。设备断连超过 30 分钟（比如放回充电仓）会清空历史，避免把待机时间算成使用耗电。

### 主界面

> **0.8.4 界面重设计**：按 UI 设计 / 交互逻辑的通用原则（Material 3 排版层级、NN/G 48dp 触控目标、格式塔接近性、
> Fitts 定律、Don't Make Me Think 的视觉层级）整体重排了 `MainActivity`。

- **排版角色**：Headline 26 / Title 17 / Body 14 / Label 12；间距令牌 4/8/12/16/20/28；所有触控目标 ≥ 48dp；
  主色 `#2E8B3D` 只用于「选中 / 主动作」，其余信息全部用中性墨色分级
- **卡片**：24dp 圆角、无描边、elevation 1；设备卡在宽屏自动铺成多列网格（单台设备时满宽）
- **统一界面字体**：显式加载系统 Noto Sans CJK SC，不受平板主题字体（如手写体）影响，也不会被系统 `font_scale` 放大
- **电量趋势折线图**：近 6 小时，每台设备一条线（`Chart.java` 纯 Canvas 手绘，不引第三方库），
  带 0/25/50/75/100 刻度和时间轴；数据点就是每次采到的电量样本
- **每台设备一张卡片**：图标按电量染色、大号百分比、进度条、分耳明细、预计可用时间、多久前更新
- **胶囊文字卡片**：预览胶囊置顶（和真胶囊同一套宽度/滚动判定），字号满行滑块，
  字体 9 个芯片两行 5+4，透明度滑块，自定义字体文件名提示
- **低电量提醒阈值**：5% / 10% / 15% / 20% 可选，直接决定胶囊什么时候弹提示；
  「耳机单独一档」默认折叠成一行，点开展开耳机档，再点当前选中档可取消、恢复「跟随上面」
- **深色模式**：跟随系统日夜切换，卡片 / 图表 / 按钮同步配色
- 通知栏已经有全部信息，这个界面主要用来看历史和调设置。**点通知会打开这个界面**；胶囊只做展示，点它不会跳转

### 从 PC 端同类工具抄的交互

参考了 [BlueGauge](https://github.com/iKineticate/BlueGauge)（托盘数字/圆环图标、阈值可调、设备别名、重连通知）、
[Wireless-Device-Battery-Monitor](https://github.com/krisgfx9/Wireless-Device-Battery-Monitor)（任务栏显示、低电变红、充电标记）
和 [HeadsetControl](https://github.com/Sapd/HeadsetControl)，挑了几个能在手机上成立的：

| 抄来的习惯 | 在这儿的落地 |
|---|---|
| 托盘图标直接写电量数字 | 悬浮球里就是百分比，底色随电量走 |
| 低电量阈值可配置 | 主界面 5/10/15/20 四档 |
| 面板一键刷新 | 通知栏加了「刷新」按钮，不开 App 也能马上重扫 |
| 点面板外面自动收起 | 胶囊展开后点别处就收起 |
| 电量历史曲线 | 主界面折线图 |
| 显示"多久没更新" | 卡片上标「刚刚 / 3 分钟前更新」 |

### 状态栏空间不够怎么办

状态栏图标位有限（一般 6 个左右），普通通知多了会把我们挤掉。两招一起用：

**节流 —— 少占位**

- 单条汇总模式：N 台设备只占 1 个图标（默认开启）。想要每台一个图标，把 `SINGLE_NOTIFICATION` 改成 `false`。
- 读不到电量的在线设备（如那台单连接固件的键盘）**不占图标位**，只在展开视图里标「不支持读取」。

**开源 —— 抢得到位**

- 通知通道用 `IMPORTANCE_HIGH`：状态栏图标溢出时系统按重要级排序，HIGH 排在普通通知前面。
- 图标本身承载信息：取**电量最低**那台设备的图形，一眼看出谁快没电了。

## 四条读取路径

按优先级依次尝试，前一条失败才走下一条：

| 顺序 | 路径 | 通道 | 覆盖设备 |
|---|---|---|---|
| 1 | 厂商私有 SPP | RFCOMM `00001101-…` + TL 协议 | realme / OPPO / OnePlus 耳机 |
| 2 | 标准电池服务 | GATT `0x180F` / `0x2A19` | 手写笔、多数 BLE HID 键盘鼠标 |
| 3 | HID 私有协议 | BLE HID `0x2A4E` Feature Report | 英菲克 IN9 等需要主动查询的设备 |
| 4 | **假冒 HFP AG** | RFCOMM `0x111E` + 苹果私有扩展 | **BR/EDR 单模头戴（CIYINSO Mars Max）** |
| 5 | SPP 通道探测 | 枚举厂商 RFCOMM 通道试连抓包 | 诊断用，默认关闭 |

第 5 条是**探测型**：遇到完全未知的设备时，代码会把它暴露的所有非标准 RFCOMM 通道列出来、
逐个试连、抓 2 秒原始字节，再用 `ProbeActivity` 把结果打出来 —— 拿到数据后才能补解析规则。

### 协议细节

**realme TL 协议**（`RealmeBuds.java`，参考 [realme-buds-control](https://github.com/madesh-ops/realme-buds-control)，MIT）

```
帧:    AA <varint len> 00 00 <packet>      len = packet 长度 + 2
包:    <cmd u16LE> <seq u8> <len u16LE> <payload>
电量:  cmd 0x0106 → <count> (<type> <level|charging<<7>)…   type 1左 2右 3仓
应答:  cmd 最高位置 1，payload[0] = 状态码（0 = 成功）
```

**英菲克 IN9**（`HidVendor.java`，参考 [InphicBatteryTray-IN9](https://github.com/MRXie-zf/InphicBatteryTray-IN9)，MIT）

```
通道:  Feature Report，报告 ID 0x0C，帧长 33 字节
握手:  0C 01 F0 00 <seq> 01 01 FF     （只写）
查询:  0C 01 20 00 <seq> 00 00        （写 → 等 10ms → 读回 33 字节）
响应:  buf[2]==0x20 回显，buf[6]!=0 有效
       buf[0x12]=电量%  buf[0x13]=1放电/2充电  buf[0x15]=在线
```

**狼蛛 AULA**：官方软件读电量直接用系统标准蓝牙电池服务，没有私有协议 —— 走第 2 条即可。

**HFP 假冒 AG（苹果私有扩展）** —— `HfpAg.java`

BR/EDR 单模头戴既没有 LE 也没有 GATT，Windows 能显示它们的电量是因为系统蓝牙栈通过 HFP 拿到了电平。
这条路可以自己走一遍：连到耳机的 HFP AG 通道，按规范应答 AT 指令，让它以为对面是 iPhone：

```
HF(耳机) → AG(我们):  AT+XAPL=ABCD-1234-0100,10      （声明苹果配件）
AG(我们) → HF:        +XAPL=iPhone,7                 （假装是 iPhone）
HF(耳机) → AG(我们):  AT+IPHONEACCEV=1,1,9           （电量档位 9 = 100%）
```

电量是 0..9 的档位，映射成 `(n+1)*10` 百分比。实测 CIYINSO Mars Max 报 `9 → 100%`，
与 Windows 上 BatteryHub 显示的数值一致。这条连接独立于系统那一路，不影响正在播放的音频。

> 为什么 BLE HID 能发 Feature Report：HID 服务 `0x1812` 里的 Report 特征 `0x2A4E` 等价于 Windows 的 `HidD_SetFeature` / `HidD_GetFeature`，所以 Windows 上逆向出来的帧可以原样搬过来。

## 构建

不依赖 Gradle，`build.sh` 直接调 SDK 工具链（aapt2 → javac → d8 → zipalign → apksigner）。

需要：

- JDK 17
- Android SDK：`build-tools;34.0.0` + `platforms;android-34`

改 `build.sh` 顶部的三个路径后运行：

```bash
bash build.sh
# 产物：build/btbattery.apk
```

## 安装

```bash
adb install -r build/btbattery.apk
adb shell pm grant com.gujiu.btbattery android.permission.BLUETOOTH_CONNECT
adb shell pm grant com.gujiu.btbattery android.permission.POST_NOTIFICATIONS
adb shell am start -n com.gujiu.btbattery/.MainActivity
```

首次打开会申请通知和蓝牙权限，然后自动开始扫描已配对设备。前台服务常驻，收到 `BOOT_COMPLETED` 会自启。

**开机自启已实测**（联想 ZUXOS / Android 16）：重启后服务自动拉起、通知栏直接出电量，且不弹任何界面——
`BootReceiver` 只启动服务，`MainActivity` 带 `excludeFromRecents`，不会出现在最近任务里。

### 诊断

```bash
# dump 某台设备的全部 GATT 服务/特征码/返回值
adb shell am start -n com.gujiu.btbattery/.ProbeActivity --es name realme --ei timeout 40
adb logcat -s BTPROBE
```

### 扫描策略

早期版本是「遍历所有已配对设备、逐台串行试四条路径」，8 台设备里有一半是关机的，每台白等 6 秒超时，
一轮要 50 秒左右。现在改成三点（思路参考 BatteryHub 的 `poll_collections`——它只处理当前有活接口的设备）：

1. **只探在线设备**：用 `BluetoothManager.getConnectedDevices()` + HEADSET/A2DP profile 代理取「当前真正连着」的集合，
   离线的直接跳过，不再为它等超时。
2. **并行探测**：每台设备一个线程（固定 6 线程池），互不等待，总耗时 ≈ 最慢那一台。
3. **记住有效路径**：每台设备上次成功的路径（TL / BAS / HID / HFP）存起来，下轮优先走它，避免反复重试死路。

效果：**50 秒 → 2.4 秒**（8 台配对设备、2 台在线）。日志里每次扫描会打一行
`scan 2384ms, online=3, shown=2`。

> 注意：`getConnectedDevices(HEADSET/A2DP)` 必须先拿到 profile 代理才有返回值，
> 代理是异步的；在代理就绪前，音频类设备按「先探着」处理，否则纯经典蓝牙的耳机会被误判为离线。

### 设备发现

参考 BatteryHub 从系统设备树枚举的做法（它按 container 把同一台设备的经典/LE 节点合并，
没有驱动的设备也会建条目、电量标未知），这里对应做两件事：

- **按 MAC 去重**：同一台设备的经典 + LE 两条链路只算一台（realme 就是双模，A2DP 和 LE 同时在线）。
- **读不到也列出来**：在线但拿不到电量的设备进 `UNREADABLE`，展开视图里显示「不支持读取」，
  既不占图标位，又能让你确认「它被识别了，只是读不到」。

## 已知限制

- **Android 16 会把同一应用的多条通知合并**成一张卡片（`AUTOGROUP`），状态栏只显示一个图标。这是系统行为，应用层关不掉。
- 部分 ROM 的状态栏默认不显示通知图标，需要在系统设置里打开。
- **realme 耳机同一时间只接受一个控制连接**，手机上的 realme Link 必须关闭，否则读不到。
- realme 耳机不接受通用 LE GATT 连接，标准电池服务对它是死路，只能走 SPP。
- 英菲克不同代次协议不通用（IN9 是 Feature Report 主动查询，IN10 是 Input Report 被动推送），代码目前只实现了 IN9。

### 实测读不到的设备（供参考，别重复踩坑）

| 设备 | 现象 | 原因 |
|---|---|---|
| 廉价 BLE 薄膜键盘 | 有 `0x180F/0x2A19`，但第三方连不上（`status=147` / 无回调），唯一成功一次读 `0x2A19` 返回 `status=10` | 固件只允许单个 GATT 客户端，系统 HID host 占着链路 |

这类设备除非 root 抓 HCI（`btsnoop_hci.log`），否则拿不到电量。

> CIYINSO Mars Max 最初也被归到「读不到」——LE 无、GATT over BR/EDR 返回 133、厂商 SPP 是回显口、
> 厂商 AT 广播 45 秒零事件。后来发现它的电量走的是 HFP 苹果私有扩展，用「假冒 AG」的方式拿下了，
> 见上面的第 4 条路径。

### 踩过的坑：`getBondedDevices()` 返回空

在 ZUXOS（联想）上遇到过：权限明明 `granted=true`，`getBondedDevices()` 却返回 0 台。原因是 **UID 级 AppOps 被置成 `ignore`**，覆盖了包级授权：

```bash
adb shell cmd appops get --uid <uid> BLUETOOTH_CONNECT     # Uid mode: ignore
adb shell cmd appops set --uid <uid> BLUETOOTH_CONNECT allow
```

包名级 `cmd appops set <pkg> ...` 改不动 UID 级，必须带 `--uid`。

### 另一个坑：克隆空间导致启动弹窗

设备上若有「应用分身/克隆空间」（第二用户，如 user 900），`adb install` 会同时装两份，
启动时会弹「选择用户」，`am start` 报 `delivered to currently running top-most instance` 且进程不启动：

```bash
adb shell pm uninstall --user 900 <包名>
adb shell am start --user 0 -n <包名>/.MainActivity
```

## 隐私

- 不联网，不上传任何数据。
- 只读取已配对设备的电量，不写入设备、不改设置。

## 许可

MIT。协议知识来自上述 MIT 项目，代码为本项目重写。
