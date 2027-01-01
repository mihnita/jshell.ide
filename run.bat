@echo off
java -jar -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 -Dsun.stdout.encoding=UTF-8 -Dsun.stderr.encoding=UTF-8 -Dnative.encoding=UTF-8 target\jshell-ide-1.0-SNAPSHOT.jar %*
rem java -jar target\jshell-ide-1.0-SNAPSHOT.jar %*
