# Compatibility

The third-party clients that modbus-java-server was tested against, on 2026-12-25, with
release 0.2.0.

## Test conditions

- Each third-party library is its official release, without changes. It runs in a container, with a short test
  program that sends the requests below.
- The server and the containers run on one computer, with Java 25. The server holds four zeroed tables of
  10000 items.
- For the tests, the server admits every client and allows every write. By default it admits none and allows none.
- No physical device was used.

Each client makes these 9 checks:

1. Write one register (function 06).
2. Read the register back (03).
3. Write ten coils (15).
4. Read the coils back (01).
5. Write three registers (16).
6. Read the registers back (03).
7. Read two input registers (04).
8. Read ten discrete inputs (02).
9. Read an address outside the tables, and get exception 02 (illegal data address).

## Summary

| Client | Version | Modbus TCP | Reads (01 to 04) | Writes (06, 15, 16) | Exception response | Checks passed |
|---|---|---|---|---|---|---|
| pymodbus | 3.16.3 | Yes | Yes | Yes | Yes | 9 of 9 |
| libmodbus | 3.2.0 | Yes | Yes | Yes | Yes | 9 of 9 |
| j2mod | 3.4.0 | Yes | Yes | Yes | Yes | 9 of 9 |
| simonvetter/modbus | 1.6.4 | Yes | Yes | Yes | Yes | 9 of 9 |

In total: 4 clients, 36 of 36 checks passed. No result is Partial or No, so there are no notes.

## Modbus/TCP Security

The server admits every client that has a certificate of its authority. Only the role `operator` may write.

| Client | What was checked | Result |
|---|---|---|
| simonvetter/modbus 1.6.4 | the 9 checks, with the role `operator` | 9 of 9 |
| simonvetter/modbus 1.6.4 | the role `viewer` reads, and its writes get exception 01 | Yes |
| simonvetter/modbus 1.6.4 | no certificate, or a certificate of another authority | refused |
| OpenSSL 3.5.10 | TLS 1.3 with `TLS_AES_128_GCM_SHA256` and `TLS_AES_256_GCM_SHA384` | served |
| OpenSSL 3.5.10 | TLS 1.2 with ECDHE, ECDSA or RSA keys, and AES-GCM of 128 or 256 bits | served |
| OpenSSL 3.5.10 | TLS 1.1, a CBC suite, ChaCha20-Poly1305, RSA key exchange | refused by the server |
| OpenSSL 3.5.10 | a resumed session, TLS 1.2 and 1.3 | the role still decides |
| OpenSSL 3.5.10 | a request for a maximum fragment length of 512 bytes | granted |

## Not tested

- RTU and ASCII with a third-party master.
- Function 05 and functions 07, 08, 11, 12, 17, 20 to 24 and 43 with these clients.
- Physical devices and serial hardware.

## Legend

| Value | Meaning |
|---|---|
| Yes | Every check passed. |
| Partial | Some checks passed. A note gives the difference and the setting that works around it. |
| No | The checks failed. A note gives the cause. |
| – | The implementation does not have the feature, or it was not tested. |

These projects are independent of this one. The versions are the tested ones.
