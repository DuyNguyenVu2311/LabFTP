# Biên dịch rồi mở LabFTP, không cần NetBeans.
#   powershell -ExecutionPolicy Bypass -File scripts\run.ps1

$ErrorActionPreference = "Stop"
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)   # chương trình đọc config.properties ở thư mục dự án

New-Item -ItemType Directory -Force -Path build\classes | Out-Null
$srcFiles = Get-ChildItem -Path src -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
javac -encoding UTF-8 -d build\classes $srcFiles
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# javac không chép các trang HTML, CSS, JS của bản web
Copy-Item -Recurse -Force src\doanmonhoc\web\pages build\classes\doanmonhoc\web

java -cp build\classes doanmonhoc.DoAnMonHoc
