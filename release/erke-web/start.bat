@echo off
chcp 65001 >nul
title 二课助手 网页版
cd /d "%~dp0"

where node >nul 2>nul
if errorlevel 1 (
  echo.
  echo   未检测到 Node.js
  echo   请先安装：https://nodejs.org   （选 LTS 版本，一路下一步即可）
  echo   装完重新双击本文件
  echo.
  pause
  exit /b
)

node server.js

echo.
echo   服务已停止
pause
