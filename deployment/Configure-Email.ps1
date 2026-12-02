[CmdletBinding()]
param(
    [string]$DeploymentDirectory = $PSScriptRoot,
    [string]$SmtpHost = 'smtp.gmail.com',
    [ValidateRange(1, 65535)][int]$SmtpPort = 587,
    [string]$SmtpUsername,
    [string]$PublicAppUrl = 'http://localhost:8080',
    [switch]$ImplicitTls,
    [ValidatePattern('^[a-z0-9][a-z0-9_-]*$')][string]$ProjectName = 'carhire',
    [string]$AdditionalComposeFile
)

$ErrorActionPreference = 'Stop'
$DeploymentDirectory = (Resolve-Path -LiteralPath $DeploymentDirectory).Path
if (-not (Test-Path -LiteralPath (Join-Path $DeploymentDirectory 'compose.yaml'))) { throw 'Choose the existing deployment folder containing compose.yaml.' }
if (-not $SmtpUsername) { $SmtpUsername = Read-Host 'SMTP username (sender Gmail address for Gmail)' }
if ($SmtpHost -notmatch '^[A-Za-z0-9.-]+$' -or -not $SmtpUsername -or $SmtpUsername -match '[\x00\r\n]') { throw 'Invalid SMTP host or username.' }
$url = [Uri]$PublicAppUrl
$localHttp = $url.Scheme -eq 'http' -and $url.Host -in @('localhost', '127.0.0.1', '[::1]')
if (-not $url.IsAbsoluteUri -or ($url.Scheme -ne 'https' -and -not $localHttp) -or $url.UserInfo -or $url.Query -or $url.Fragment) { throw 'Use an HTTPS application URL; HTTP is allowed only on loopback.' }
$directory = Join-Path $DeploymentDirectory 'secrets'
if (-not (Test-Path -LiteralPath $directory)) { New-Item -ItemType Directory -Path $directory | Out-Null }
if ([Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT) {
    $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    & icacls $directory /inheritance:r /grant:r "*$($sid):(OI)(CI)F" '*S-1-5-18:(OI)(CI)F' '*S-1-5-32-544:(OI)(CI)F' | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Unable to protect the secret directory.' }
} else {
    & chmod 700 $directory
    if ($LASTEXITCODE -ne 0) { throw 'Unable to protect the secret directory.' }
}
$secret = Read-Host 'SMTP app password (not your normal Gmail password)' -AsSecureString
$pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
$temporary = $null
try {
    $plain = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)
    if ($SmtpHost -eq 'smtp.gmail.com') { $plain = $plain.Replace(' ', '') }
    if ([string]::IsNullOrWhiteSpace($plain) -or $plain -match '[\x00\r\n]') { throw 'An SMTP app password is required.' }
    $path = Join-Path $directory 'smtp-password'
    $temporary = Join-Path $directory ([IO.Path]::GetRandomFileName())
    [IO.File]::WriteAllText($temporary, $plain, [Text.UTF8Encoding]::new($false))
    if ([Environment]::OSVersion.Platform -ne [PlatformID]::Win32NT) {
        & chmod 444 $temporary
        if ($LASTEXITCODE -ne 0) { throw 'Unable to set container-readable secret permissions.' }
    }
    Move-Item -LiteralPath $temporary -Destination $path -Force
} finally {
    $plain = $null
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)
    $secret.Dispose()
    if ($temporary -and (Test-Path -LiteralPath $temporary)) { Remove-Item -LiteralPath $temporary -Force }
}
$settings = @("SMTP_HOST=$SmtpHost", "SMTP_PORT=$SmtpPort", "SMTP_USERNAME=$SmtpUsername", "PUBLIC_APP_URL=$($url.AbsoluteUri)", "SMTP_STARTTLS=$((-not $ImplicitTls.IsPresent).ToString().ToLowerInvariant())", "SMTP_SSL=$($ImplicitTls.IsPresent.ToString().ToLowerInvariant())")
[IO.File]::WriteAllLines((Join-Path $DeploymentDirectory 'email-settings.env'), $settings, [Text.UTF8Encoding]::new($false))
$emailCompose = Join-Path $DeploymentDirectory 'compose.email.yaml'
if ([IO.Path]::GetFullPath((Join-Path $PSScriptRoot 'compose.email.yaml')) -ne [IO.Path]::GetFullPath($emailCompose)) {
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'compose.email.yaml') -Destination $emailCompose
}
$arguments = @('compose', '--project-name', $ProjectName, '--env-file', 'settings.env', '--file', 'compose.yaml', '--file', 'compose.email.yaml')
if ($AdditionalComposeFile) { $arguments += @('--file', $AdditionalComposeFile) }
Push-Location $DeploymentDirectory
try {
    & docker @arguments up --detach --no-deps --no-build --pull never --wait --wait-timeout 180 backend
    if ($LASTEXITCODE -ne 0) { throw 'Email settings were saved, but backend restart failed.' }
} finally { Pop-Location }
Write-Output 'SMTP configured. In app Settings, save an authorized sender address and verify your personal recovery email. For loopback URLs, open emailed links on this computer.'
