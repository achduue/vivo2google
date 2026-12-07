# vivo 转谷歌动图（Android GUI）

> 单文件 Google Motion Photo · by 酷安

把 vivo / iQOO 的「实况照片」转成 **单文件 Google 动态照片（Motion Photo）**，可以在
Google 相册里正常播放。界面仿照 [MotionSwap](https://github.com/Shiniese/MotionSwap)
的深色单页布局，但功能只保留 vivo → Google 这一个方向。

这是桌面脚本 [vivo-motion-photo-to-google](https://github.com/achduue/vivo-motion-photo-to-google)
的安卓 GUI 版本：同一套字节级封装规则，装到手机上直接选图、转换、落盘。

## 支持两种 vivo 输入

| 输入 | 例子 | 处理 |
|---|---|---|
| 配对模式 | `IMG_xxx.jpg` + 同名 `IMG_xxx.mp4` | 按 vivo 私有 id 配对（失败时按同名+目录兜底），剥掉 mp4 末尾 vivo 的 `uuid` 盒，再封装 |
| 嵌入式模式 | 单个 `IMG_xxx.jpg` 内含 MP4 | 按 XMP 里 `Item:Semantic="MotionPhoto"` 的 `Item:Length` 定位视频段，切出来重新封装 |

输出统一为 MotionPhoto2 / 三星风格的容器（Google 相册认可的形状）：

```
JPEG（XMP 改写为 Google 容器描述）
+ 24 字节 MotionPhoto_Data 头
+ MP4（已剥 vivo 私有尾盒）
+ 31 字节 MotionPhoto_Version 块
+ 44 字节 SEFH/SEFT 尾
```

XMP 声明 `Primary(Padding=24)` + `MotionPhoto(Length=视频+尾块)`，`MotionPhotoPresentationTimestampUs=-1`；
读取方用 `fileSize - videoLength` 定位视频，正好落在第一字节视频数据上。像素与视频都不重新编码。

## 用法

1. 安装 `build/vivo2google.apk`（minSdk 30）。
2. 「系统相册选取」挑照片，或「按相册导入」整本相册。首次会申请照片 + 视频读取权限，
   请选「允许访问所有照片和视频」——只给部分访问时枚举不到同名 mp4。
3. 列表会显示每一张的判定结果：`配对视频 xxx.mp4` / `内含视频 N MB` / `未找到配对视频`。
   底部「日志」看每次检测/转换的原因，「说明」里有作者信息。
4. 「保留原始文件名」开关（默认开）：开 → `IMG_xxx.jpg`；关 → `MVIMG_IMG_xxx.jpg`。
   同名自动加 `_1`、`_2`，不会覆盖。
   「转换后删除原图」开关（默认关）：转换成功后由系统弹窗确认，删除源 jpg 及同名 mp4。
5. 点「开始转换」。结果写到 `Pictures/<输出目录>/`。
6. 底部「日志」：每次检测/转换的原因与失败详情都在里面，可一键复制；
   日志同时写入 `Android/data/com.dsh.vivo2google/files/vivo2google.log`，重启不丢。

## 构建（不需要电脑）

APK 在这台安卓手机上直接构建：`bash build.sh`。

- 资源编译用官方 `aapt2`（Google 只发 x86_64），在 aarch64 上通过 `qemu-user` +
  `/opt/x86root` 里解出的 x86_64 glibc 运行，包装成 `/usr/local/bin/aapt2-qemu`；
- `javac` / `d8` / `apksigner` / `zipalign` / `keytool` 都是 JVM 工具或 arm64 程序；
- 没有 Gradle，也没有 androidx：界面用系统 View 手写，依赖只有 `android.jar`，
  所以 dex 只有 48 KB。

## 已知限制

- 只做 vivo → Google。小米/华为/三星格式不识别，也不做反向转换。
- 输出容器与 Google 相册的兼容性由上层 MotionPhoto2 规则保证；vivo 相册自己不一定认这个形状。
- 不重新编码，原视频若不是 8bit 4:2:0 全范围，个别桌面播放器可能发黑。
- 增益图（Ultra HDR）字节原样保留，但 XMP 里不声明 `GainMap` item —— 与桌面工具的做法一致。


## 版本历史

| 版本 | 内容 |
|---|---|
| 1.00 | 首个可用版：vivo 配对 / 嵌入式两种输入 → 单文件 Google 动图 |
| 1.01 | 配对修复：vivo 事件 id 非十六进制、选择器合成文件名、按拍摄时间兜底 |
| 1.04 | 运行日志（可复制、写文件持久化）与 MVIMG_ 前缀开关；修复 Bad file descriptor |
| 1.05 | 文件名选项改为「保留原始文件名」 |
| 1.06 | UI 重排：卡片式设置区、底部导航、强调色按钮、by 酷安 署名与作者二维码 |
| 1.07 | 底部导航收紧并居中 |
| 1.08 | 新增「转换后删除原图」选项（含同名 mp4，系统确认） |

（1.02 / 1.03 是中间构建，未单独提交，故不单列。）

## 许可

GPL-3.0，见 [LICENSE](LICENSE)。

<p align="center">
  <sub>微信赞赏码</sub><br>
  <img src="docs/donate.png" width="150" alt="微信赞赏码">
</p>
