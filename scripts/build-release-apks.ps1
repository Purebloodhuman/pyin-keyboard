[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$architectures = 'arm64-v8a', 'armeabi-v7a', 'x86_64', 'x86'

Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    $apkDirectory = 'app/build/outputs/apk/debug'
    foreach ($architecture in $architectures) {
        & .\gradlew.bat :app:assembleDebug "-PpyinAbi=$architecture"
        if ($LASTEXITCODE -ne 0) {
            throw "Could not build the $architecture APK."
        }

        $metadata = Get-Content -LiteralPath "$apkDirectory/output-metadata.json" -Raw | ConvertFrom-Json
        $apk = $metadata.elements | Select-Object -First 1
        $releaseDirectory = "app/build/release-apks/v$($apk.versionName)"
        $filename = "Pyin-Keyboard-$($apk.versionName)-$architecture.apk"
        New-Item -ItemType Directory -Path $releaseDirectory -Force | Out-Null
        Copy-Item -LiteralPath "$apkDirectory/$($apk.outputFile)" -Destination "$releaseDirectory/$filename"
    }

    Write-Output "APKs are ready in $releaseDirectory"
} finally {
    Pop-Location
}
