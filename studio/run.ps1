# Запуск відеостудії. Усе лежить у цій папці: Python, програми, моделі.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$here = $PSScriptRoot
try {
  $k = Add-Type -Name P -Namespace W -PassThru -MemberDefinition '[DllImport("kernel32.dll")] public static extern uint SetThreadExecutionState(uint f);'
  $k::SetThreadExecutionState([uint32]2147483649) | Out-Null        # не засинати, поки працює
  $uv = Join-Path $here 'tools\uv\uv.exe'
  if (-not (Test-Path $uv)) {
    Write-Host 'Готую Python...'
    New-Item -ItemType Directory -Force (Join-Path $here 'tools\uv') | Out-Null
    $zip = Join-Path $here 'tools\uv.zip'
    & curl.exe -fL --retry 5 -s -o $zip 'https://github.com/astral-sh/uv/releases/latest/download/uv-x86_64-pc-windows-msvc.zip'
    if ($LASTEXITCODE -ne 0) { throw 'Не завантажився Python. Перевір інтернет і запусти ще раз.' }
    Expand-Archive $zip (Join-Path $here 'tools\uv') -Force
    Remove-Item $zip
  }
  $env:UV_CACHE_DIR = Join-Path $here 'tools\uv-cache'
  $env:UV_PYTHON_INSTALL_DIR = Join-Path $here 'tools\python'
  $env:PYTHONUTF8 = '1'
  & $uv run --no-project --managed-python --python 3.12 --with 'kokoro-onnx==0.7.0' --with 'opencv-python-headless' --with 'imageio-ffmpeg' --with 'pillow' (Join-Path $here 'studio.py')
  if ($LASTEXITCODE -ne 0) { throw "Студія зупинилась, код $LASTEXITCODE. Скажи Claude, він прочитає журнал." }
} catch {
  Write-Host "$_" -ForegroundColor Red
  Add-Content (Join-Path $here 'studio.log') "ПОМИЛКА: $_" -Encoding UTF8
}
Read-Host 'Натисни Enter, щоб закрити'
