@echo off
rem P0 统一启动入口包装（docs/34 §4）：解决 PowerShell 执行策略禁止直接运行 .ps1 的问题。
pwsh -NoProfile -ExecutionPolicy Bypass -File "%~dp0run.ps1" %*
exit /b %ERRORLEVEL%
