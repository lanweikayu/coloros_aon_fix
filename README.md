# ColorOS AON Fix

这是一个基于 Android 标准 `AttentionService` 的注视不息屏实现，用于修复特定
ColorOS 半 GSI 环境中原厂 AON 服务与设备相机 HAL 不兼容的问题。

应用包名和组件：

```text
lwky.oplus.aon/.AONAttentionService
```

仓库只包含 AON 应用、framework-res 静态 overlay 的核心源码和一键构建脚本，不包含：

- 设备提取文件、反编译分析、日志或测试记录
- 原厂 APK、framework JAR、系统镜像或其他厂商文件
- APK 成品、私钥、个人签名或设备备份
- 通用刷入脚本

## 工作原理

Android 的 `AttentionDetector` 在屏幕即将超时时调用 `AttentionService`。本项目临时打开
前摄，启用 Camera2 SIMPLE/FULL 人脸元数据检测：

- 检测到人脸立即返回 `PRESENT=1`。
- 至少观察 20 帧且 1.8 秒后仍无人脸，返回 `ABSENT=0`。
- 最近 20 秒内真实检测到过人脸时，允许一次相机冷启动短暂漏检。
- 成功、失败、取消或超时都会关闭会话、CameraDevice 和 ImageReader。

它不做人脸身份识别，不保存或上传图像。`ImageReader` 仅用于提供 Camera2 输出 Surface，
取得的帧会立即关闭。

## 一键构建

依赖：

- Linux、Bash 4+
- JDK 17（编译目标为 Java 8）
- Android SDK Platform 36
- Android SDK Build-Tools 36，需包含 `aapt2`、`d8`、`apksigner`
- `zip`、`sha256sum`

设置 Android SDK 路径后执行：

```bash
export ANDROID_SDK_ROOT="$HOME/Android/Sdk"
./build.sh
```

脚本会自动定位最新的 SDK platform 和 build-tools，并输出：

```text
build/aon_app.apk
build/overlay.apk
build/SHA256SUMS.txt
```

校验产物：

```bash
sha256sum -c build/SHA256SUMS.txt
```

第一次构建会在 `.local/aon-build.jks` 生成本地签名。`.local/` 已被 Git 忽略。已经把同包名
APK 装入系统后，不要删除该密钥，否则后续版本会出现签名不一致。也可以通过以下变量使用
自己的 keystore：

```bash
AON_KEYSTORE=/path/to/key.jks \
AON_KEY_ALIAS=aon \
AON_KEY_PASSWORD='your-password' \
./build.sh
```

此签名不是 Android 平台签名，仅用于给本项目两个 APK 提供稳定的本地签名。

## 系统内置需要修改的内容

警告：以下内容会直接修改只读系统分区，只适用于已解锁并有可靠 recovery/fastbootd
恢复手段的设备。路径、SELinux 标签和 Binder 事务号都与 ROM 有关，不能原样套用到其他
机型或系统版本。修改前必须备份当前槽位和所有被替换文件。

### 1. 替换 AON 应用

先备份原厂文件，再将 `build/aon_app.apk` 放到原 AON 路径：

```text
/my_product/app/AONService/AONService.apk
```

目标属性：

```text
owner: root:root
mode: 0644
SELinux: u:object_r:system_file:s0
```

本项目不是修改或重新签名原厂 AONService.apk，而是用全新的标准 AttentionService 实现
替换该路径。原目录的 `lib/` 和 `oat/` 不需要删除，但务必把真正的原厂 APK 单独保存。

### 2. 安装静态 framework-res overlay

将 `build/overlay.apk` 放到：

```text
/my_product/overlay/lwky.oplus.aon.frameworkres.overlay.product.apk
```

目标属性：

```text
owner: root:root
mode: 0644
SELinux: u:object_r:vendor_overlay_file:s0
```

overlay 修改四个资源：

```text
config_adaptive_sleep_available = true
config_attentionMaximumExtension = 12000000
config_defaultAttentionService = lwky.oplus.aon/lwky.oplus.aon.AONAttentionService
config_systemVisualIntelligence = lwky.oplus.aon
```

原厂 `aon.frameworkres.overlay.product.apk` 必须备份后改为非 `.apk` 后缀，避免两个静态
overlay 同时覆盖相同资源。新 overlay 使用独立包名，是为了避免 PackageManager 中原厂
overlay 的签名历史与本地签名冲突。

### 3. 修改 CAMERA 默认授权

将 ROM 原有的 AON 默认授权 XML 中包名从 `com.aiunit.aon` 改为 `lwky.oplus.aon`。本次验证
设备使用：

```text
/my_product/etc/permissions/oplus_aon_grant_permissions_list.xml
```

内容：

```xml
<?xml version="1.0" encoding="utf-8"?>
<packages>
    <default-grant-permissions package="lwky.oplus.aon">
        <permission name="android.permission.CAMERA"/>
    </default-grant-permissions>
</packages>
```

重启后权限必须显示 `GRANTED_BY_DEFAULT`，不能只依靠一次性的 `pm grant`。

### 4. 处理 ColorOS 电源回调身份问题

在本次验证的 ColorOS 16 ROM 中，framework 收到 `PRESENT=1` 后不会真正更新显示活动时间。
原因是 system_server 转发 Attention 回调时保留了远端应用的 Binder 身份。未修改
`services.jar` 的做法是：由 init 启动 UID 0 桥接，只监听本服务的日志：

```text
OplusAON: attention result=1
```

收到日志后，以当前 uptime 补交 attention 类型的 userActivity：

```sh
event_time="$(awk '{printf "%.0f", $1 * 1000}' /proc/uptime)"
service call power 14 i32 0 i64 "$event_time" i32 4 i32 0
```

事务号 `14` 只在本次 Android 16 ROM 验证过，OTA 或更换 ROM 后必须重新确认
`IPowerManager.userActivity` 的事务号。当前验证环境 SELinux 为 Permissive；Enforcing ROM
应创建专用 sepolicy domain，不应通过关闭 SELinux 解决。

对应的 init 服务需要在 `sys.boot_completed=1` 后启动桥接进程，并确保主进程 PPID 为 1、
UID 为 0。`ABSENT=0`、失败和其他日志不得触发电源事件。

当前 ROM 使用的桥接脚本路径为 `/system/bin/lwky-oplus-aon-bridge.sh`：

```sh
#!/system/bin/sh

TAG="OplusAONBridge"

while true; do
    /system/bin/logcat -b main -T 0 -v raw -s OplusAON:I '*:S' 2>/dev/null |
        while IFS= read -r line; do
            case "$line" in
                *"attention result=1 "*)
                    event_time="$(/system/bin/awk \
                        '{printf "%.0f", $1 * 1000}' /proc/uptime)"
                    if /system/bin/service call power 14 \
                            i32 0 i64 "$event_time" i32 4 i32 0 \
                            >/dev/null 2>&1; then
                        /system/bin/log -t "$TAG" \
                            "bridged PRESENT at uptime=$event_time"
                    else
                        /system/bin/log -t "$TAG" "failed to bridge PRESENT"
                    fi
                    ;;
            esac
        done
    /system/bin/sleep 2
done
```

属性应为 `root:root`、`0755`、`u:object_r:system_file:s0`。当前 ROM 对应的
`/system/etc/init/lwky-oplus-aon.rc`：

```text
service lwky_oplus_aon_bridge /system/bin/sh /system/bin/lwky-oplus-aon-bridge.sh
    class late_start
    user root
    group root log readproc
    disabled
    seclabel u:r:shell:s0

on property:sys.boot_completed=1
    start lwky_oplus_aon_bridge
```

rc 属性应为 `root:root`、`0644`、`u:object_r:system_file:s0`。这里使用 `shell` SELinux 域
只因为验证 ROM 为 Permissive；Enforcing ROM 需要单独适配策略。

### 5. 启用用户设置

系统文件安装完成并重启后执行：

```sh
adb shell settings put secure adaptive_sleep 1
```

如果该值为 `null` 或 `0`，即使 APK、overlay 和权限都正确，PowerManager 也不会自动发起
注视检查。

## 重启后验证

```sh
adb shell pm path lwky.oplus.aon
adb shell dumpsys package lwky.oplus.aon | grep -E 'codePath=|versionName=|CAMERA: granted'
adb shell cmd attention getAttentionServiceComponent
adb shell cmd overlay lookup android android:string/config_defaultAttentionService
adb shell settings get secure adaptive_sleep
adb shell dumpsys power | sed -n '/AttentionDetector:/,+8p'
```

预期：

- APK 路径为 `/my_product/app/AONService/AONService.apk`
- CAMERA 为 `granted=true` 且带 `GRANTED_BY_DEFAULT`
- 默认组件为 `lwky.oplus.aon/.AONAttentionService`
- `adaptive_sleep=1`，`AttentionDetector.mIsSettingEnabled=true`

功能探针：

```sh
adb shell input keyevent 224
adb shell cmd attention call checkAttention
sleep 4
adb shell cmd attention getLastTestCallbackCode
adb shell logcat -d -b main -s OplusAON:I OplusAONBridge:I '*:S'
adb shell dumpsys media.camera | grep -A4 'Active Camera Clients'
```

返回值 `1` 表示检测到人脸，`0` 表示没有检测到人脸。每次检查完成后
`Active Camera Clients` 必须为空。

## 回滚

从 recovery、fastbootd 或可用的 root shell 恢复以下原厂文件：

- 原厂 `AONService.apk`
- 原厂 `aon.frameworkres.overlay.product.apk`
- 原厂 CAMERA 默认授权 XML

同时删除新 overlay 和 init 桥接文件，清除可能存在的 `/data` 更新版本，然后重启。不要在
没有验证原厂备份哈希的情况下执行回滚。

## 已验证环境

- Lenovo TB522FU，系统伪装型号 OPD2409
- Android 16 / SDK 36
- ColorOS 16.0.9 半 GSI
- 当前槽位 A、动态分区、Virtual A/B
- ext4 根文件系统
- SELinux Permissive

其他设备或 ROM 仅可参考实现思路，不能假定系统路径、资源名、电源 Binder 事务号或
SELinux 行为相同。
