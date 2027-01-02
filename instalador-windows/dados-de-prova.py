# Dados INVENTADOS para a prova do instalador: dados-de-prova.py <banco> semear|ler
# A saida e ASCII (acentos como \uXXXX) para atravessar o PowerShell sem se estragar.
import datetime
import json
import sqlite3
import sys

banco, acao = sys.argv[1], sys.argv[2]
conexao = sqlite3.connect(banco, timeout=30)
if acao == "semear":
    amanha = (datetime.datetime.now() + datetime.timedelta(days=1)).replace(hour=10, minute=0, second=0, microsecond=0)
    inicio = int(amanha.timestamp() * 1000)
    conexao.execute("insert into services (id, name, durationMinutes, priceCents, active) values ('prova-servico', 'Corte', 30, 3500, 1)")
    conexao.execute("insert into professionals (id, name, active) values ('prova-barbeiro', 'Barbeiro Inventado', 1)")
    conexao.execute(
        "insert into clients (id, name, phone, source, nameConfirmed) values ('prova-cliente', ?, '', null, 1)",
        ("Jo\u00e3o Concei\u00e7\u00e3o Inventado",),
    )
    conexao.execute(
        "insert into appointments (id, clientId, professionalId, serviceId, startsAtEpochMs, endsAtEpochMs, status, priceCents)"
        " values ('prova-horario', 'prova-cliente', 'prova-barbeiro', 'prova-servico', ?, ?, 'CONFIRMED', 3500)",
        (inicio, inicio + 30 * 60 * 1000),
    )
    conexao.commit()
elif acao != "ler":
    sys.exit("acao desconhecida: " + acao)
linhas = conexao.execute(
    "select c.name, s.name, p.name, a.startsAtEpochMs, a.endsAtEpochMs, a.status, a.priceCents from appointments a"
    " join clients c on c.id = a.clientId join services s on s.id = a.serviceId"
    " join professionals p on p.id = a.professionalId where a.id = 'prova-horario'"
).fetchall()
conexao.close()
if not linhas:
    sys.exit("o horario inventado nao esta no banco")
print(json.dumps(linhas))
