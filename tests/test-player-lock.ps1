# Run player lock checks against the built plugin: as the hub in a fresh disposable directory, then as a match server two folders below it.
$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot -Parent
$jdk = $env:JAVA_HOME
if (-not $jdk) {
    $jdk = (Get-ChildItem "$env:USERPROFILE/.vscode/extensions/redhat.java-*/jre/*" | Select-Object -First 1).FullName
}
$gradleCache = $env:GRADLE_USER_HOME
if (-not $gradleCache) { $gradleCache = "$env:USERPROFILE/.gradle" }
$dependency = (Get-ChildItem "$gradleCache/caches/modules-2/files-2.1/Anuken/Mindustry/v157.4" -Recurse -Filter '*.jar' | Select-Object -First 1).FullName
$testRoot = Join-Path $repo "build/player-lock-tests/$([guid]::NewGuid())"
New-Item -ItemType Directory -Force "$testRoot/classes" | Out-Null
$classpath = "$repo/build/classes/java/main;$dependency"
& "$jdk/bin/javac.exe" -encoding UTF-8 -sourcepath "$testRoot/classes" -cp $classpath -d "$testRoot/classes" "$PSScriptRoot/PlayerLockTest.java"
if ($LASTEXITCODE -ne 0) { throw 'Test compilation failed.' }
Push-Location $testRoot
try {
    & "$jdk/bin/java.exe" -cp "$testRoot/classes;$classpath" Extinction.vpn.PlayerLockTest hub
    if ($LASTEXITCODE -ne 0) { throw 'Player lock checks failed on the hub.' }
} finally {
    Pop-Location
}
# The match server reads ..\..\config\evict-locks.txt, the list the hub run left.
New-Item -ItemType Directory -Force "$testRoot/duel-workers/duel-6568" | Out-Null
Push-Location "$testRoot/duel-workers/duel-6568"
try {
    & "$jdk/bin/java.exe" -cp "$testRoot/classes;$classpath" Extinction.vpn.PlayerLockTest worker
    if ($LASTEXITCODE -ne 0) { throw 'Player lock checks failed on the match server.' }
} finally {
    Pop-Location
}
