@echo off
setlocal
cd /d "%~dp0"

rem jar 名称与顶层目录名一致（此处不含中文字面量，避免编码问题）
for %%I in ("%CD%") do set "APPNAME=%%~nxI"

if not defined APPNAME (
    echo [ERROR] Cannot determine the application name from the folder path.
    pause
    exit /b 1
)

if not exist "%APPNAME%.jar" (
    echo [ERROR] %APPNAME%.jar not found. Please run build.bat first.
    pause
    exit /b 1
)

rem 把 lib\*.jar 放进 classpath（存在时）：JDBC 驱动是运行时反射加载的，
rem 没有它程序仍能启动（内存兜底模式），有它才会真正连 MySQL。
set "LIBCP="
if exist "lib\*.jar" set "LIBCP=;%~dp0lib\*"

rem 一个进程里同时启动服务端（后台线程，端口 9527）与客户端登录窗。
rem 若只想启动服务端，可执行：java -cp "%APPNAME%.jar" Main --server-only
start "" javaw -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "%~dp0%APPNAME%.jar%LIBCP%" Main
exit /b 0
