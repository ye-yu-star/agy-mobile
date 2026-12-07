<#
.SYNOPSIS
    Copies the official agy-android ARM64 Bionic binary into app/src/main/jniLibs/arm64-v8a/libagy.so.

.DESCRIPTION
    Packaging the executable as libagy.so under jniLibs/arm64-v8a with extractNativeLibs=true
    allows Android to extract it to nativeLibraryDir with execute permissions, avoiding Android 10+
    W^X restrictions on writable app directories. libagy.so is git-ignored and must never be committed.
#>
[CmdletBinding()]
param(
    [string]$SourcePath = $env:AGY_ANDROID_BINARY,
    [switch]$Force,
    [switch]$VerifyOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

if ([string]::IsNullOrWhiteSpace($SourcePath)) {
    throw "No source binary specified. Pass -SourcePath <path-to-agy-android> or set the AGY_ANDROID_BINARY environment variable."
}

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$TargetDir = Join-Path $RepoRoot "app\src\main\jniLibs\arm64-v8a"
$TargetPath = Join-Path $TargetDir "libagy.so"

function Test-Arm64ElfBinary {
    param([Parameter(Mandatory = $true)][string]$FilePath)

    $stream = [System.IO.File]::OpenRead($FilePath)
    try {
        $header = New-Object byte[] 20
        $bytesRead = $stream.Read($header, 0, 20)
        if ($bytesRead -lt 20) {
            throw "File '$FilePath' is smaller than 20 bytes ($bytesRead bytes)."
        }

        # ELF magic: 7F 45 4C 46, EI_CLASS=2 (64-bit), EI_DATA=1 (little-endian), e_machine=0x00B7 (EM_AARCH64)
        $isElf = ($header[0] -eq 0x7F -and $header[1] -eq 0x45 -and $header[2] -eq 0x4C -and $header[3] -eq 0x46)
        $is64BitLe = ($header[4] -eq 0x02 -and $header[5] -eq 0x01)
        $eMachine = [BitConverter]::ToUInt16($header, 18)

        if (-not ($isElf -and $is64BitLe -and $eMachine -eq 0x00B7)) {
            $hex = ($header | ForEach-Object { $_.ToString("X2") }) -join " "
            throw "File '$FilePath' is not an ARM64 (AArch64) ELF64 binary. Header: $hex"
        }
    }
    finally {
        $stream.Dispose()
    }
}

if (-not (Test-Path -LiteralPath $SourcePath -PathType Leaf)) {
    throw "Source agy-android binary not found at: $SourcePath`nPass -SourcePath or set AGY_ANDROID_BINARY."
}

Test-Arm64ElfBinary -FilePath $SourcePath
$sourceHash = (Get-FileHash -LiteralPath $SourcePath -Algorithm SHA256).Hash
$sourceSize = (Get-Item -LiteralPath $SourcePath).Length

if ($VerifyOnly) {
    if (-not (Test-Path -LiteralPath $TargetPath -PathType Leaf)) {
        throw "Target libagy.so does not exist at: $TargetPath"
    }
    Test-Arm64ElfBinary -FilePath $TargetPath
    $targetHash = (Get-FileHash -LiteralPath $TargetPath -Algorithm SHA256).Hash
    if ($targetHash -ne $sourceHash) {
        throw "SHA-256 mismatch between source ($sourceHash) and target ($targetHash)."
    }
    Write-Output "OK: libagy.so verified ($sourceSize bytes, SHA-256: $targetHash)"
    exit 0
}

New-Item -ItemType Directory -Path $TargetDir -Force | Out-Null

if ((Test-Path -LiteralPath $TargetPath -PathType Leaf) -and (-not $Force)) {
    $existingHash = (Get-FileHash -LiteralPath $TargetPath -Algorithm SHA256).Hash
    if ($existingHash -eq $sourceHash) {
        Write-Output "UP-TO-DATE: $TargetPath ($sourceSize bytes, SHA-256: $existingHash)"
        exit 0
    }
}

Copy-Item -LiteralPath $SourcePath -Destination $TargetPath -Force
$copiedHash = (Get-FileHash -LiteralPath $TargetPath -Algorithm SHA256).Hash
if ($copiedHash -ne $sourceHash) {
    throw "Copy integrity verification failed: expected $sourceHash, got $copiedHash"
}

Write-Output "COPIED: $SourcePath -> $TargetPath ($sourceSize bytes, SHA-256: $copiedHash)"
