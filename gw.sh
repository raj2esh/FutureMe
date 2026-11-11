#!/bin/bash
# Run gradle on himtenduh: ./gw.sh <gradle args>   (log in ~/RJ/FutureMe/logs/last.log)
ssh himtenduh "source ~/RJ/FutureMe/env.sh; cd ~/RJ/FutureMe && ./gradlew --console=plain $* > logs/last.log 2>&1; echo exit=\$?; grep -E '^(e|w): |FAILED|BUILD|tests completed|error:' logs/last.log | head -60"
