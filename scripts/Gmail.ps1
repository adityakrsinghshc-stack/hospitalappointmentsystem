$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
$java='..\..\work\jdk17.0.21_1\bin\java.exe'
if (!(Test-Path $java)) { $java=(Get-Command java.exe).Source }
Write-Host 'This enables real doctor notices and patient waitlist confirmations. Use a dedicated Gmail sender and authorized addresses only.'
Write-Host 'No patient reminder or text message will be sent by this demo.'
$env:SMTP_USERNAME=(Read-Host 'Sender Gmail address').Trim()
if ($env:SMTP_USERNAME -notmatch '^[^@\s]+@gmail\.com$') {throw 'Use a Gmail sender address.'}
$env:APP_MAIL_FROM=$env:SMTP_USERNAME
$env:SMTP_HOST='smtp.gmail.com'
$env:SMTP_PORT='587'
$env:SMTP_AUTH='true'
$env:SMTP_STARTTLS='true'
$jar=(Resolve-Path './portal.jar').Path
try {
    $password=Read-Host '16-character Google app password (hidden)' -AsSecureString
    $env:SMTP_PASSWORD=[System.Net.NetworkCredential]::new('', $password).Password.Replace(' ','')
    if ($env:SMTP_PASSWORD.Length -ne 16) {throw 'Expected a 16-character app password.'}
    $listener=Get-NetTCPConnection -State Listen -LocalPort 8095 -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($listener) {
        $proc=Get-CimInstance Win32_Process -Filter "ProcessId=$($listener.OwningProcess)"
        if ($proc.Name -ne 'java.exe' -or !$proc.CommandLine.Contains($jar) -or !$proc.CommandLine.Contains('--server.port=8095')) {
            throw 'Port 8095 is busy. Stop the local portal with Ctrl+C in its window and try again.'
        }
        if ((Read-Host 'Restart the running local portal to apply Gmail settings? Type YES') -cne 'YES') { return }
        Stop-Process -Id $proc.ProcessId
        Start-Sleep -Seconds 2
    }
    Write-Host 'After startup, open http://127.0.0.1:8095/ and sign in again. Leave this window open.'
    & $java -jar $jar --spring.profiles.active=demo --server.address=127.0.0.1 --server.port=8095 '--spring.datasource.url=jdbc:h2:file:./data/portal;MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE' --app.base-url=http://127.0.0.1:8095 --app.mail.mode=demo --app.doctor.smtp=true --app.sms.enabled=false --app.ai.enabled=false --spring.mail.test-connection=true --spring.mail.properties.mail.smtp.ssl.checkserveridentity=true
} finally {
    $env:SMTP_PASSWORD=$null
    if ($password) { $password.Dispose() }
}
