param(
    [ValidateSet('text', 'json', 'sarif')]
    [string] $Format = 'json',
    [string] $Changes = 'com.npechecker.demo.SampleTarget:24'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    mvn -q -DskipTests test-compile
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    $classpath = 'target/classes;target/test-classes;' + (
        (mvn -q dependency:build-classpath -Dmdep.outputFile=/dev/stdout) -join ''
    )

    java -cp $classpath com.npechecker.NpeCheckerMain `
        --classes target/test-classes `
        --changes $Changes `
        --format $Format
    exit $LASTEXITCODE
}
finally {
    Pop-Location
}
