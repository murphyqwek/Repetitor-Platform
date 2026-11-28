#Requires -Version 7.0

param([switch]$OnlineLesson)

$ErrorActionPreference = 'Stop'
Push-Location -LiteralPath $PSScriptRoot
try {
    docker compose version --short | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Docker Compose is required.' }

    if (!(Test-Path -LiteralPath '.env')) {
        $secretNames = @(
            'POSTGRES_PASSWORD', 'REDIS_PASSWORD', 'EDUCATION_DB_PASSWORD', 'MINIO_ROOT_PASSWORD',
            'EDUCATION_S3_SECRET_KEY', 'EDUCATION_CURSOR_KEY', 'ASSIGNMENT_DB_PASSWORD',
            'ASSIGNMENT_S3_SECRET_KEY', 'ASSIGNMENT_CURSOR_KEY', 'ASSIGNMENT_IDENTITY_SIGNING_KEY',
            'ASSIGNMENT_EDUCATION_SIGNING_KEY', 'STUDENT_CREDENTIALS_KEY'
        )
        $dotenv = Get-Content -LiteralPath '.env.example' -Raw
        foreach ($name in $secretNames) {
            $secret = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
            $dotenv = $dotenv -replace "(?m)^$name=(?=`r?$)", "$name=$secret"
        }
        New-Item -ItemType File -Path '.env' -Value $dotenv | Out-Null
        if (!$IsWindows) {
            chmod 600 .env
            if ($LASTEXITCODE -ne 0) { throw 'Unable to restrict permissions on .env.' }
        }
    }

    if ($OnlineLesson) {
        $lessonSecrets = @(
            'LESSON_DB_PASSWORD', 'LESSON_MONGO_ROOT_PASSWORD', 'LESSON_MONGO_PASSWORD',
            'LESSON_MONGO_REPLICA_KEY', 'LESSON_S3_SECRET_KEY', 'LIVEKIT_API_KEY', 'LIVEKIT_API_SECRET'
        )
        $dotenv = Get-Content -LiteralPath '.env' -Raw
        foreach ($name in $lessonSecrets) {
            if ($dotenv -match "(?m)^$name=\S+\s*$") { continue }
            $secret = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).ToLowerInvariant()
            if ($dotenv -match "(?m)^$name=[^\r\n]*") {
                $dotenv = $dotenv -replace "(?m)^$name=[^\r\n]*", "$name=$secret"
            }
            else { $dotenv = $dotenv.TrimEnd() + "`n$name=$secret`n" }
        }
        Set-Content -LiteralPath '.env' -Value $dotenv -NoNewline
    }

    $keyDir = Join-Path $PSScriptRoot '.local-docker'
    $privateKey = Join-Path $keyDir 'jwt_private.pem'
    $publicKey = Join-Path $keyDir 'jwt_public.pem'
    $hasPrivateKey = Test-Path -LiteralPath $privateKey -PathType Leaf
    $hasPublicKey = Test-Path -LiteralPath $publicKey -PathType Leaf
    if ($hasPrivateKey -xor $hasPublicKey) { throw 'The JWT key pair in .local-docker is incomplete.' }
    if (!$hasPrivateKey) {
        New-Item -ItemType Directory -Path $keyDir -Force | Out-Null
        if (!$IsWindows) {
            chmod 700 $keyDir
            if ($LASTEXITCODE -ne 0) { throw 'Unable to restrict permissions on .local-docker.' }
        }
        $rsa = [Security.Cryptography.RSA]::Create(2048)
        try {
            [IO.File]::WriteAllText($privateKey, $rsa.ExportPkcs8PrivateKeyPem())
            [IO.File]::WriteAllText($publicKey, $rsa.ExportSubjectPublicKeyInfoPem())
        }
        finally { $rsa.Dispose() }
        if (!$IsWindows) {
            # The directory protects the host files; the containers mount the individual files.
            chmod 644 $privateKey $publicKey
            if ($LASTEXITCODE -ne 0) { throw 'Unable to set permissions on the local JWT keys.' }
        }
    }

    $profiles = if ($OnlineLesson) { @('--profile', 'lesson') } else { @() }
    docker compose @profiles up -d --build --wait --wait-timeout 240
    if ($LASTEXITCODE -ne 0) { throw 'Docker Compose failed to start the local stack.' }
    Write-Host 'Platform: http://localhost:8090'
}
finally { Pop-Location }
