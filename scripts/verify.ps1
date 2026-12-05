$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path

Write-Host '==> Control plane: mvn verify'
& mvn -q -f (Join-Path $root 'control-plane\pom.xml') verify
if ($LASTEXITCODE -ne 0) { throw "Maven verification failed: $LASTEXITCODE" }

$workerPython = Join-Path $root 'worker\.venv\Scripts\python.exe'
if (-not (Test-Path $workerPython)) { $workerPython = 'python' }
Write-Host '==> Worker: pytest'
& $workerPython -m pytest (Join-Path $root 'worker\tests') -q --basetemp (Join-Path $root 'worker\.pytest-tmp-verify')
if ($LASTEXITCODE -ne 0) { throw "Worker tests failed: $LASTEXITCODE" }

Write-Host '==> Scripts: syntax'
& $workerPython -m py_compile `
    (Join-Path $root 'scripts\e2e_demo.py') `
    (Join-Path $root 'scripts\fault_injection.py') `
    (Join-Path $root 'loadtest\locustfile.py')
if ($LASTEXITCODE -ne 0) { throw "Python syntax check failed: $LASTEXITCODE" }

Write-Host '==> Compose: resolved configuration'
$compose = 'D:\tool\runtimes\compose\docker-compose.exe'
if (Get-Command docker -ErrorAction SilentlyContinue) {
    & docker compose version | Out-Null
    if ($LASTEXITCODE -eq 0) {
        & docker compose -f (Join-Path $root 'docker-compose.yml') `
            -f (Join-Path $root 'deploy\compose.observability.yml') config --quiet
    }
} elseif (Test-Path $compose) {
    & $compose -f (Join-Path $root 'docker-compose.yml') `
        -f (Join-Path $root 'deploy\compose.observability.yml') config --quiet
} else {
    Write-Host 'Docker/Compose unavailable; skipped Compose validation.'
}
if ($LASTEXITCODE -ne 0) { throw "Compose validation failed: $LASTEXITCODE" }

Write-Host '==> Git whitespace check'
& git -C $root diff --check
if ($LASTEXITCODE -ne 0) { throw 'git diff --check failed' }

Write-Host 'All available local verification steps passed.'
