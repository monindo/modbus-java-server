# Security of the server

This page explains why the server refuses by default, in which order it checks a request, and what it cannot protect.
The [server reference](../reference/server-api.md) gives the settings.

## Closed until you open it

A Modbus write can move equipment. A server that accepts everything by default is dangerous when a person forgets one
setting. So the server has no default address to listen on, admits no client and accepts no write. Each opening is a
line of your program that a person can read and review.

Reads are different. When you admit a client, it can read all the data, unless you set a read policy.

## Why the checks have an order

The server does the cheap checks first: the address of the client, the limits, the header and the rate. Then it reads
the request, and applies the request policy. Your data model comes last. So your code sees only a request that is
correct and permitted, and a client that sends too much costs little.

## What an address proves

On plain Modbus, the address of the client is the only thing that identifies it. An address can be forged, and all the
programs of one computer have the same address. An address filter is a good first lock, not a proof.

With [Modbus/TCP Security](../how-to/secure-with-tls-and-roles.md), the client shows a certificate. The certificate can
hold a role, and a policy can use the role. This is the only case where the server knows who asks.

## What the server cannot protect

- It has limits for each address. An attack from many addresses needs a protection in the network.
- It calls your data model in several threads. If your model is slow, the clients wait.
- If your model sends the requests to a serial line, each permitted client can reach the devices on that line.
- Plain Modbus has no encryption: a computer on the path can read and change the traffic.

## What you must do

- Put the server in a separate network. Let a firewall select who can reach its port.
- Permit only the writes that you need, by address and quantity.
- Check each written value in your data model before you act on it.
- Do not use the library for a safety function.
