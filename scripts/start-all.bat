@echo off
chcp 65001 >nul
title 启动 Nacos 和 Redis

:: 设置工作目录
cd /d "E:\develop"

echo [1/2] 正在启动 Nacos（单机模式）...
cd /d "E:\develop\nacos\nacos\bin"
:: 使用 start 命令开启新窗口，避免阻塞当前窗口
start "Nacos" cmd /c "startup.cmd -m standalone"

:: 等待几秒，确保 Nacos 开始启动
timeout /t 5 /nobreak >nul

echo [2/2] 正在启动 Redis...
cd /d "E:\develop\redis\Redis-x64-5.0.14.1"
:: 使用 start 命令开启新窗口，并指定配置文件
start "Redis" cmd /c "redis-server.exe redis.windows.conf"

echo 所有服务已尝试启动，请查看弹出的窗口是否有报错。
pause