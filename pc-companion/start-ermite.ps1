$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$Model = "mradermacher/UI-TARS-1.5-7B-GGUF:Q4_K_M"
$LlamaCommand = Get-Command "llama" -ErrorAction SilentlyContinue
if (-not $LlamaCommand) {
    Write-Host "llama.cpp is required. Install it with: winget install llama.cpp" -ForegroundColor Yellow
    Write-Host "Then close and reopen PowerShell, and run this script again."
    exit 1
}

python -m pip install -r "$PSScriptRoot\requirements.txt"

# Permit only private-network access to the companion API and discovery port.
if (-not (Get-NetFirewallRule -DisplayName "Ermite Kyubi Vision API" -ErrorAction SilentlyContinue)) {
    New-NetFirewallRule -DisplayName "Ermite Kyubi Vision API" -Direction Inbound -Action Allow -Protocol TCP -LocalPort 9932 -Profile Private | Out-Null
}
if (-not (Get-NetFirewallRule -DisplayName "Ermite Kyubi Discovery" -ErrorAction SilentlyContinue)) {
    New-NetFirewallRule -DisplayName "Ermite Kyubi Discovery" -Direction Inbound -Action Allow -Protocol UDP -LocalPort 9933 -Profile Private | Out-Null
}

$LlamaArgs = "serve -hf $Model --host 127.0.0.1 --port 9931 -c 4096 --n-gpu-layers 0"
Start-Process -FilePath "powershell.exe" -ArgumentList @("-NoExit", "-Command", "llama $LlamaArgs")

Write-Host "Starting Ermite Kyubi local vision API on port 9932..."
Write-Host "The first model launch downloads about 5.7 GB. This is CPU inference; expect slow responses." -ForegroundColor Yellow
Write-Host "ByteDance warns that GGUF quantized accuracy is not guaranteed. Do not enable automatic actions based only on this model." -ForegroundColor Yellow
Write-Host "Keep this PC and phone on the same private Wi-Fi."
python -m uvicorn server:app --host 0.0.0.0 --port 9932
