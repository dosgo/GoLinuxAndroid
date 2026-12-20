# GoLinuxAndroid

在 Android 上运行的 Linux 虚拟机（Alpine / Debian），基于 [goccy/go-linux](https://github.com/goccy/go-linux)，无需 root。只做 Android / arm64。

## 功能

- 系统镜像可选 Alpine 3.22.8（musl，默认，体积最小）或 Debian 13 trixie-slim（glibc 2.41，可直接运行官方 glibc 二进制，如 code-server）
- 真实内核，ext4 持久磁盘（2 / 4 / 8 / 16 GB，只能扩容），两个发行版各自使用独立根盘
- 内存可选 1 / 2 / 3 GB，处理器可选 2 / 4 / 6 vCPU
- 设置里选择 RegionJIT（默认）或 BasicBlockJIT，下次启动虚拟机时生效
- 启动后自动开启 SSH（`root` / `golinux`，端口 2224）
- 应用内「终端」页：Termux TerminalView（xterm-256color）渲染，直接以 PTY 连接 guest 的 shell（不用 SSH），带 ESC/TAB/CTRL/方向键/ALT/PASTE 快捷键栏，支持双指缩放字号
- 前台服务保活，切后台 SSH 不断
- 首次引导、首页状态、设置页；主题跟随系统

## 使用

1. 安装并打开 App，完成首次引导
2. 点击「启动虚拟机」
3. 用 SSH 连接手机 2224 端口，用户 `root`，密码 `golinux`

## 数据

- 系统盘、已装软件：Alpine 保存在 `rootfs.img`，Debian 保存在 `rootfs-debian.img`，重启保留，切换镜像互不影响
- `/data`：共享目录，重启保留
- `/tmp` 和运行中的进程：重启不保留
- 卸载 App 会删除全部数据

## 构建

仓库已包含 AAR，可直接执行 `./gradlew :app:assembleDebug`，Windows 使用 `gradlew.bat :app:assembleDebug`。

需要重编 AAR 时，先在 Linux 或 WSL 中准备 unkernel 工具链，然后在项目根目录生成两个 JIT 共用的内核模块：

```bash
mkdir -p build/smp-kernel
git clone https://github.com/dosgo/unkernel.git build/smp-kernel/unkernel
git -C build/smp-kernel/unkernel checkout --detach b552cd324fcbf8dda8009bbbc42f97fe8ce855fb
(cd build/smp-kernel/unkernel && kernel/build.sh smp)
git clone https://github.com/dosgo/linux-wasm.git build/smp-kernel/linux-wasm
git -C build/smp-kernel/linux-wasm checkout --detach 75c830f7d078e4de42da88bd9894f5c0a7d09d9e
make -C build/smp-kernel/linux-wasm smp-basicblock-bundle
```

终端模块 `terminal-emulator` / `terminal-view` 来自 Termux（本地副本，见 Podroid 项目），预编译的 `libtermux.so` 和 `libgolinux-bridge.so` 已随仓库提交；需要重编时执行 `bash scripts/build-terminal-libs.sh`（需要 `ANDROID_NDK_HOME`）。

在装有 Go、gomobile、Android SDK 和 NDK 的环境中设置 `ANDROID_HOME` 和 `ANDROID_NDK_HOME`，然后执行：

```bash
bash scripts/build-aar.sh
./gradlew clean assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## go-linux 改动

本仓库的 `go/go.mod` 固定了 [dosgo/go-linux](https://github.com/dosgo/go-linux) 的 SMP 提交。它在原有 Android 补丁上加入多 vCPU 和 JIT 选择。原 Android 补丁包括：

- `linux.go`：新增 `Config.BaseMounts`、`Config.RootDiskImage`
- `container.go`：`enterRoot` 支持用 `/data/rootfs.img` 的 ext4 loop（`commit=5`）作 overlay upper/work
- `mount.go`：每台机器共享一个 9p 服务（base mount 与 `/data` 共用 vsock 端口）
- `internal/hostfs/dir.go`：宿主拒绝硬链接时退化为复制文件；创建后补 `chmod`（Android umask）
- `internal/jit`、`internal/translate`、`internal/hostfs`、`internal/hostprog/guest`：构建约束增加 `android/arm64`

## 性能对比

同一台手机（2602BRT18C），用仓库根目录的 `bench.sh` 在各自 guest 内运行。
这是旧版的数据。GoLinux：1 vCPU / 2GB / BasicBlockJIT；Podroid：4 vCPU / 4GB。

| 项目 | GoLinux BasicBlockJIT | Podroid QEMU TCG | Podroid AVF (KVM) |
|---|---:|---:|---:|
| dd 写 32MB | **40 ms** | 150 ms | 50 ms |
| dd 读 32MB | **20 ms** | 60 ms | 10 ms |
| sha256 32MB | 380 ms | 730–800 ms | **310–350 ms** |
| seq + sort 20 万行 | 1270 ms | 5150 ms | **500 ms** |
| sort 20 万行 | 870–970 ms | 3000–3780 ms | **370–380 ms** |

## 性能测试脚本

仓库根目录的 `perf.sh` 在 guest 内运行（把脚本拷进 guest 后执行 `sh /root/perf.sh`，或直接在 VS Code 终端里运行），完整报告写到 `/tmp/perfbench/report.txt`，末尾附「idle vs 冷编译负载」汇总表：

- **微基准**：无竞争互斥锁、竞争互斥锁（futex 唤醒）、CAS 自旋锁、原子加/CAS/LDAR-STLR 交接、goroutine 切换与 channel ping-pong、定时器、`time.Now`、直接调用/接口分发、fib、map、分配
- **VS Code 交互指标**：`/bin/true` 与 `sh -c true` 启动延迟、VS Code 自带 node 启动耗时、5ms 定时器唤醒延迟、文件 stat/open/read/创建写删除、回环 TCP 与 HTTP 往返、对 VS Code server 端口的 HTTP ping、用 VS Code 的 node 测事件循环延迟
- **Go 冷编译**：`go build encoding/json`（`-p 4`、`go clean -cache`、`-toolexec` 逐工具计时），给出总耗时与 compile/asm 合计
- **负载下交互**：第二次冷编译在后台运行时重跑上面的交互探测，和空闲态并排对比

`SKIP_LOAD=1 sh perf.sh` 可跳过两次冷编译，只跑微基准与空闲态交互探测。脚本内嵌探测程序的 Go 源码，会优先使用预编译的 `/root/perfbench`，找不到才在 guest 里现编（冷缓存下较慢）。

## 说明

如需重建随 APK 打包的镜像：

- Alpine：先运行 `scripts/make-alpine-image.sh`，再在装有 apk、erofs-utils 和 Python 3 的 Linux 环境中以 root 运行 `bash scripts/bundle-e2fsprogs.sh app/src/main/assets/alpine.img`。
- Debian（glibc）：先运行 `scripts/make-debian-image.sh`，再在装有 qemu-user-static、erofs-utils 和 Python 3 的 Linux/WSL 环境中以 root 运行 `bash scripts/bundle-debian-packages.sh app/src/main/assets/debian.img`（预装 OpenSSH、e2fsprogs、ca-certificates，apt 源指向清华镜像）；脚本最后会生成 `app/src/main/assets/debian.img.gz`（APK 首次启动时解压成 `debian-e2fsprogs.img`）。

- Alpine 内置 e2fsprogs，创建和扩容根盘均可离线完成；首次启用 SSH 需要联网安装 OpenSSH
- Debian 镜像已预装 OpenSSH 和 e2fsprogs，首次启动无需联网
- guest 内无法运行 Docker/Podman 容器网络
- `root/golinux` 仅演示用，长期使用请改密码或密钥登录
