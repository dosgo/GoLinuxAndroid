# GoLinuxAndroid

在 Android 上运行的 Alpine Linux 虚拟机，基于 [goccy/go-linux](https://github.com/goccy/go-linux)，无需 root。只做 Android / arm64。

## 功能

- Alpine Linux 3.22.8，真实内核，ext4 持久磁盘（2 / 4 / 8 / 16 GB，只能扩容）
- 内存可选 1 / 2 / 3 GB，CPU JIT 加速
- 启动后自动开启 SSH（`root` / `golinux`，端口 2222）
- 前台服务保活，切后台 SSH 不断
- 首次引导、首页状态、设置页；主题跟随系统

## 使用

1. 安装并打开 App，完成首次引导
2. 点击「启动虚拟机」
3. 用 SSH 连接手机 2222 端口，用户 `root`，密码 `golinux`

## 数据

- 系统盘、已装软件：保存在 `rootfs.img`，重启保留
- `/data`：共享目录，重启保留
- `/tmp` 和运行中的进程：重启不保留
- 卸载 App 会删除全部数据

## 构建

```bash
bash scripts/build-aar.sh
./gradlew clean assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## 说明

- 首次启动和磁盘扩容需要联网
- 单 vCPU，不支持多核；guest 内无法运行 Docker/Podman 容器网络
- `root/golinux` 仅演示用，长期使用请改密码或密钥登录
