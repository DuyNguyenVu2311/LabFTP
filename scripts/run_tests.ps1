# Script biên dịch và chạy toàn bộ 5 bộ kiểm thử tự động của dự án DoAnMonHoc.
# Cách chạy từ PowerShell:
#   powershell -ExecutionPolicy Bypass -File scripts\run_tests.ps1

$ErrorActionPreference = "Stop"
# Đường dẫn tương đối, vì javac đọc sai thư mục có dấu tiếng Việt
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
$root = "."
$classesDir = Join-Path $root "build\classes"
$testClassesDir = Join-Path $root "build\test\classes"
$uiOutDir = Join-Path $root "build\test\ui-screenshots"

New-Item -ItemType Directory -Force -Path $classesDir, $testClassesDir, $uiOutDir | Out-Null

Write-Host "[1/3] Bien dich ma nguon (src)..."
$srcFiles = Get-ChildItem -Path (Join-Path $root "src") -Recurse -Filter "*.java" | ForEach-Object { Resolve-Path -LiteralPath $_.FullName -Relative }
javac -encoding UTF-8 -d $classesDir $srcFiles
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# javac không chép các trang HTML, CSS, JS của bản web
Copy-Item -Recurse -Force (Join-Path $root "src\doanmonhoc\web\pages") (Join-Path $classesDir "doanmonhoc\web")

Write-Host "[2/3] Bien dich bo kiem thu (test)..."
$testFiles = Get-ChildItem -Path (Join-Path $root "test") -Recurse -Filter "*.java" | ForEach-Object { Resolve-Path -LiteralPath $_.FullName -Relative }
javac -encoding UTF-8 -cp $classesDir -d $testClassesDir $testFiles
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host "[3/3] Chay 5 bo kiem thu tu dong (java -ea)..."
$cp = "$classesDir;$testClassesDir"

& java -ea -cp $cp doanmonhoc.HashAndStorageTest
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

& java -ea -cp $cp doanmonhoc.DataStoreTest
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

& java -ea -cp $cp doanmonhoc.ProtocolTransferTest
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

& java -ea -cp $cp doanmonhoc.WebServerTest
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

& java -ea -cp $cp doanmonhoc.SwingUiSmokeTest "$uiOutDir"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host "ALL TESTS PASSED (5/5). Anh Swing luu tai: $uiOutDir"
