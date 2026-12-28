# Proxy Finder Android
Android sample that fetches public HTTP and SOCKS5 proxy candidates from Free Proxy World, tests them against an HTTPS endpoint, sorts by response time, and copies the best host:port.

Build with Gradle 8.7 and JDK 17: gradle assembleDebug

This is a prototype. Public proxies are untrusted; do not use them for sensitive traffic. The app does not configure Psiphon automatically, and Psiphon may not accept arbitrary upstream proxies.

Build workflow configured for push and manual runs.
