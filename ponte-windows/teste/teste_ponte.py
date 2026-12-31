"""Testa a ponte com avisos de mentira e cobra o contrato de cada id. Uso: python teste_ponte.py <caso> ..."""
import os,subprocess,json,threading,time,sys,pathlib,random,collections,tempfile
D=pathlib.Path(__file__).resolve().parent.parent/'saida';APP='Windows PowerShell'
def letras(s):return len(s.encode('utf-16-le'))//2     # como o .NET conta
def convertido(s):
    """O que a ponte escreve no campo no lugar do texto pedido (as regras estao cobradas uma a uma no caso "linhas")."""
    partes=[x if x.strip() else '\u00a0' for x in s.replace('\r\n','\n').replace('\r','\n').rstrip().lstrip('\n').split('\n')]
    r=('\u3000'*40).join(partes)
    return r if letras(r)<=768 else ('\u3000'*32).join(partes)
def caso(nome,ms,atraso,fim,entre=0,resp=None,provado=True,sobra=None,quando='msg',cancela=None,mostra=False):
    """atraso(i) = segundos entre a mensagem i e a resposta. provado = True exige tudo 'enviado'; numero = os primeiros."""
    velho=sobra and subprocess.Popen([D/'avisos-de-mentira.exe',str(int((11+fim)*1000)),'0',sobra],stdout=subprocess.DEVNULL)
    if sobra:time.sleep(10.5)
    p=subprocess.Popen([os.environ.get('PONTE',D/'ponte.exe'),APP],stdin=subprocess.PIPE,stdout=subprocess.PIPE,encoding='utf-8')
    ev=[];rec=[];t0=time.time();pronto=threading.Event();mand={}
    def manda(m,i):
        mand[m['id']]=resp(m) if resp else f"R{m['id']} para {m['de']}";time.sleep(atraso(i))
        try:
            p.stdin.write(json.dumps({'t':'resp','id':m['id'],'texto':mand[m['id']]},ensure_ascii=False)+'\n');p.stdin.flush()
            if cancela and m['de'] in cancela:time.sleep(cancela[m['de']]);p.stdin.write(json.dumps({'t':'cancelar','id':m['id']})+'\n');p.stdin.flush()
        except (ValueError,OSError):pass
    def le():
        n=0;novos={}
        for l in p.stdout:
            m=json.loads(l);m['s']=round(time.time()-t0,1);m['agora']=int(time.time()*1000);ev.append(m)
            if m['t'] in('pronto','sem_permissao'):pronto.set()
            if m['t']=='msg' and not m['antiga']:novos[m['id']]=m
            if m['t']==quando and m.get('id') in novos:threading.Thread(target=manda,args=(novos.pop(m['id']),n),daemon=True).start();n+=1
    threading.Thread(target=le,daemon=True).start();assert pronto.wait(25),'a ponte nao ficou pronta'
    f=subprocess.Popen([D/'avisos-de-mentira.exe',str(int(fim*1000)),str(int(entre*1000))]+['|'.join(x) for x in ms],stdout=subprocess.PIPE,encoding='utf-8')
    for l in f.stdout:rec.append(json.loads(l))
    f.wait();time.sleep(.5);p.stdin.close();p.wait(5)
    if velho:velho.wait(15)
    novas=[e for e in ev if e['t']=='msg' and not e['antiga']];fins=collections.defaultdict(list)
    for e in ev:
        if e['t'] in('enviado','nao_enviado','incerto','erro') and 'id' in e:fins[e['id']].append(e['t'])
    L=convertido
    chegou=collections.Counter(r['resposta'] for r in rec);print(nome,'|',dict(collections.Counter(e['t'] for e in ev)),'| chegaram',len(rec),'de',len(ms))
    def tempos():
        """Segundos desde o inicio do caso, por mensagem: chegada, apareceu, aperto e como terminou."""
        for e in novas:
            dele=[x for x in ev if x.get('id')==e['id'] and x['t']!='msg']
            apareceu=next((x['s'] for x in dele if x['t']=='apareceu'),'-')
            acabou=next((x for x in dele if x['t'] in('enviado','nao_enviado','incerto','erro')),None)
            aperto=round(acabou['apertou']/1000-t0,1) if acabou and 'apertou' in acabou else '-'
            como=('prova' if acabou['t']=='enviado' else acabou['t']+' '+acabou.get('motivo',''))+f" {acabou['s']}" if acabou else 'sem fim'
            print(f"    id {e['id']} {e['de']}: mensagem {e['s']} | apareceu {apareceu} | aperto {aperto} | {como}")
    if mostra:tempos()
    provas=sorted(e['agora']-e['apertou'] for e in ev if e['t']=='enviado' and e.get('apertou'))
    if provas:print('    do aperto a prova (ms):',provas)
    try:
        assert len(novas)==len(ms),f'{len(novas)} mensagens lidas de {len(ms)}'
        for m in novas:
            assert m['id'] in mand,f"id {m['id']} de {m['de']} ficou sem resposta: o aviso nao apareceu a tempo"
            q=fins[m['id']];n=chegou[L(mand[m['id']])]
            assert len(q)==1,f"id {m['id']} terminou {q}"
            assert n<=1,'resposta em dobro'
            assert q[0]!='enviado' or n==1,'disse enviado e nao chegou'
            assert q[0]!='nao_enviado' or n==0,'disse nao_enviado e chegou'
            assert q[0]!='erro','erro'
            antes=[e['t'] for e in ev[:next(i for i,e in enumerate(ev) if e.get('id')==m['id'] and e['t']==q[0])] if e.get('id')==m['id']]
            assert antes.count('apareceu')<=1,f"id {m['id']} apareceu duas vezes"
            assert q[0]!='enviado' or 'apareceu' in antes,f"id {m['id']} enviado sem avisar que apareceu"
            if q[0] in('enviado','incerto'):
                fim_=next(e for e in ev if e.get('id')==m['id'] and e['t']==q[0])
                assert m['quando']<=fim_.get('apertou',0)<=fim_['agora']+50,f"id {m['id']} sem a hora do aperto: {fim_.get('apertou')}"
        for r in rec:assert any(m['id'] in mand and L(mand[m['id']])==r['resposta'] and m['de']==r['quem'] for m in novas),'resposta na pessoa errada'
        longas={m['id']:letras(L(mand[m['id']])) for m in novas if letras(L(mand[m['id']]))>768}
        assert {e['id']:e['letras'] for e in ev if e['t']=='longo'}==longas,f'avisos de resposta longa: esperava {longas}'
        assert all(fins[m['id']]==['enviado'] for m in (novas if provado is True else novas[:provado])),'faltou responder'
        print('  CERTO',[(e['id'],e['t'],e['s']) for e in ev if e['t'] in('nao_enviado','incerto')])
    except AssertionError as x:
        if not mostra:tempos()
        print('  FALHOU:',x);[print('   ',e) for e in ev];print('   ',rec);sys.exit(1)
N=lambda *a:[(x,'1') for x in a]
C={
 'rapido':lambda:caso('5 clientes, resposta na hora',[(f'Cliente {i}',f'mensagem {i}') for i in range(1,6)],lambda i:0,16),
 'texto':lambda:caso('acento, emoji, linhas e 900 letras',[('Zé e Cia <b>','oi 😀 "tudo" bem?'),('Linhas','quero\numa skol\ne gelo'),('Longa','abcdefghi '*56)],lambda i:0,10,resp=lambda m:m['de']+' Olá! 😀 Escolha:\n1️⃣ Corte — R$ 35,00\n2️⃣ Barba "completa" e sobrancelha\n'+'x'*900),
 'repetida':lambda:caso('"1" duas vezes da Ana e uma da Bia',N('Ana','Ana','Bia'),lambda i:random.uniform(1.5,3),18),
 'trocada':lambda:caso('duas iguais, a segunda responde primeiro',[('Ana','1'),('Ana','1'),('Bia','1')],lambda i:[4,1.5,2][i],20),
 'juntas':lambda:caso('duas iguais respondidas quase juntas',[('Ana','1'),('Ana','1'),('Bia','1')],lambda i:[1.75,1.5,2][i],20),
 'ritmo':lambda:caso('4 clientes, espera humana',N('C1','C2','C3','C4'),lambda i:random.uniform(1.5,3.5),20),
 'vence1':lambda:caso('resposta em 4, 5 e 5,5 s',[(f'V{i}','oi') for i in range(3)],lambda i:[4,5,5.5][i],10,10,provado=1),
 'vence2':lambda:caso('resposta em 6, 6,5 e 7,5 s',[(f'V{i}','oi') for i in range(3)],lambda i:[6,6.5,7.5][i],11,10,provado=False),
 'retirado1':lambda:caso('alguem tira o aviso perto do aperto',[(f'T{i}','oi',str(x)) for i,x in enumerate((2300,2600,2900,3200,3600))],lambda i:1.2,8,5,provado=False),
 'retirado2':lambda:caso('alguem tira o aviso perto do aperto',[(f'T{i}','oi',str(x)) for i,x in enumerate((2450,2750,3050,3350,4000))],lambda i:1.2,8,5,provado=False),
 'aparece':lambda:caso('5 clientes, so responde quando o aviso aparece',[(f'Cliente {i}',f'mensagem {i}') for i in range(1,6)],lambda i:0.3,20,quando='apareceu'),
 'cancelar':lambda:caso('pedido cancelado antes do aperto e tarde demais',[('Cancela','oi'),('Fica','oi'),('Tarde','oi')],lambda i:0,22,quando='apareceu',cancela={'Cancela':0,'Tarde':3},provado=False,mostra=True),
 'sobra':lambda:caso('sobrou um aviso igual de antes',[('Ana','1'),('Bia','2')],lambda i:1,12,sobra='Ana|1'),
}
def reinicio():
    f=subprocess.Popen([D/'avisos-de-mentira.exe','14000','0','Ana|1'],stdout=subprocess.DEVNULL);v=[]
    for _ in range(2):
        p=subprocess.Popen([os.environ.get('PONTE',D/'ponte.exe'),APP],stdin=subprocess.PIPE,stdout=subprocess.PIPE,encoding='utf-8')
        for l in p.stdout:
            m=json.loads(l)
            if m['t']=='msg' and m['de']=='Ana':v.append((m['win'],m['quando']));break
        p.stdin.close();p.wait(5)
    f.wait();assert len(v)==2 and v[0]==v[1],v;print('reinicio: mesmo aviso, mesma identidade | CERTO')
C['reinicio']=reinicio
def tres():
    """Aviso com mais de dois textos nao vira mensagem: e ilegivel."""
    p=subprocess.Popen([os.environ.get('PONTE',D/'ponte.exe'),APP],stdin=subprocess.PIPE,stdout=subprocess.PIPE,encoding='utf-8');ev=[];pronto=threading.Event()
    def le():
        for l in p.stdout:
            m=json.loads(l);ev.append(m)
            if m['t']=='pronto':pronto.set()
    threading.Thread(target=le,daemon=True).start();assert pronto.wait(25),'a ponte nao ficou pronta'
    f=subprocess.Popen([D/'avisos-de-mentira.exe','6000','0','Ensaio tres|primeira linha||terceira linha'],stdout=subprocess.DEVNULL);f.wait(20)
    time.sleep(.5);p.stdin.close();p.wait(5)
    lidas=[e for e in ev if e['t']=='msg' and e['de']=='Ensaio tres']
    ruins=[e for e in ev if e['t']=='ilegivel' and abs(e.get('quando',0)-time.time()*1000)<30000]
    if lidas or not ruins:print('tres textos | FALHOU:',ev);sys.exit(1)
    print('tres textos: ilegivel | CERTO')
C['tres']=tres
def nomes():
    """A ponte exige exatamente um nome. Sem nome nao se testa rodando: o padrao antigo era o aplicativo de verdade."""
    for args in (['Teste A','Teste B'],['']):
        p=subprocess.Popen([os.environ.get('PONTE',D/'ponte.exe')]+args,stdin=subprocess.PIPE,stdout=subprocess.PIPE,encoding='utf-8')
        try:codigo=p.wait(8)
        except subprocess.TimeoutExpired:p.stdin.close();p.wait(10);print('um nome so | FALHOU: ficou rodando com',args);sys.exit(1)
        saiu=p.stdout.read()
        if codigo!=2 or 'pronto' in saiu:print('um nome so | FALHOU:',args,codigo,saiu);sys.exit(1)
    print('um nome so | CERTO')
C['nomes']=nomes
def so():
    """Contato de teste: aviso de qualquer outro nome nao existe para a ponte, nem como mensagem nem como ilegivel."""
    p=subprocess.Popen([os.environ.get('PONTE',D/'ponte.exe'),APP,'--so','Contato de Teste'],stdin=subprocess.PIPE,stdout=subprocess.PIPE,encoding='utf-8');ev=[];pronto=threading.Event()
    def le():
        for l in p.stdout:
            m=json.loads(l);ev.append(m)
            if m['t']=='pronto':pronto.set()
    threading.Thread(target=le,daemon=True).start()
    if not pronto.wait(25):print('so o contato | FALHOU: a ponte nao ficou pronta',p.poll(),ev);p.kill();sys.exit(1)
    inicio=int(time.time()*1000)
    f=subprocess.Popen([D/'avisos-de-mentira.exe','16000','0','Outra Pessoa|segredo','contato de teste|oi','Outra Pessoa|um||tres','Contato de Teste|oi'],stdout=subprocess.DEVNULL);f.wait(40)
    time.sleep(.5);p.stdin.close();p.wait(5)
    novos=[e for e in ev if e['t']=='msg' and e['quando']>=inicio];ruins=[e for e in ev if e['t']=='ilegivel' and e.get('quando',0)>=inicio]
    if [e['de'] for e in novos]!=['Contato de Teste'] or ruins:print('so o contato | FALHOU:',[(e['t'],e.get('de')) for e in ev]);sys.exit(1)
    print('so o contato de teste vira mensagem | CERTO')
C['so']=so
def linhas():
    """A troca das quebras de linha, conferida direto no ponte.exe: nenhuma entrada aqui sai do computador."""
    exe=str(pathlib.Path(os.environ.get('PONTE',D/'ponte.exe')).resolve())
    L,C_,V='\u3000'*40,'\u3000'*32,'\u00a0'
    casos=[('sem quebra nada muda','oi tudo bem','oi tudo bem'),
        ('uma quebra','a\nb','a'+L+'b'),
        ('CR+LF vale uma','a\r\nb','a'+L+'b'),
        ('CR sozinho','a\rb','a'+L+'b'),
        ('separadores do Unicode','a\u2028b\u2029c','a'+L+'b'+L+'c'),
        ('linha em branco','a\n\nb','a'+L+V+L+'b'),
        ('duas em branco','a\n\n\nb','a'+L+V+L+V+L+'b'),
        ('linha so com espacos','a\n   \nb','a'+L+V+L+'b'),
        ('nada depois da ultima linha','a\nb\n\n  \n','a'+L+'b'),
        ('nada antes da primeira','\n\na','a'),
        ('espaco no comeco da linha fica','a\n  b','a'+L+'  b'),
        ('768 ainda usa 40','x'*(768-41)+'\ny','x'*(768-41)+L+'y'),
        ('769 passa para 32','x'*(769-41)+'\ny','x'*(769-41)+C_+'y'),
        ('passa mesmo com 32 e nada e cortado','x'*900+'\ny','x'*900+C_+'y'),
        ('emoji conta como dois','\U0001F600'*364+'\ny','\U0001F600'*364+C_+'y')]
    codigos=lambda s:','.join(str(b[0]|b[1]<<8) for b in zip(*[iter(s.encode('utf-16-le'))]*2))
    s=("$m=[Reflection.Assembly]::LoadFile('"+exe+"').GetType('Ponte').GetMethod('Linhas',[Reflection.BindingFlags]'NonPublic,Static');"
       "foreach($linha in [IO.File]::ReadAllLines($env:CASOS)){$t=-join($linha.Split(',')|ForEach-Object{[string][char][int]$_});"
       "($m.Invoke($null,[object[]]@($t)).ToCharArray()|ForEach-Object{[int]$_}) -join ','}")
    with tempfile.TemporaryDirectory() as pasta:
        arquivo=pathlib.Path(pasta)/'casos.txt';arquivo.write_text(''.join(codigos(e)+'\n' for _,e,_ in casos),encoding='ascii')
        r=subprocess.run(['powershell','-NoProfile','-Command',s],capture_output=True,encoding='oem',errors='replace',timeout=90,env=dict(os.environ,CASOS=str(arquivo)))
    veio=r.stdout.split()
    erros=[nome for i,(nome,_,esperado) in enumerate(casos) if i>=len(veio) or veio[i]!=codigos(esperado)]
    if erros or len(veio)!=len(casos):print('quebras de linha | FALHOU:',erros,r.stderr[:400]);sys.exit(1)
    print(f'quebras de linha: {len(casos)} casos | CERTO')
C['linhas']=linhas
def longo():
    """Resposta que passa de 768 sai inteira e a ponte conta isso; a curta nao conta."""
    caso('resposta longa e curta',[('Longa','oi'),('Curta','oi')],lambda i:0,10,resp=lambda m:'x'*900+'\nfim' if m['de']=='Longa' else 'a\nb')
C['longo']=longo
def regras():
    """Duas decisoes da ponte conferidas direto no ponte.exe, sem vigiar aplicativo nenhum."""
    exe=str(pathlib.Path(os.environ.get('PONTE',D/'ponte.exe')).resolve())
    s=("$t=[Reflection.Assembly]::LoadFile('"+exe+"').GetType('Ponte');$f=[Reflection.BindingFlags]'NonPublic,Static';"
       "$p=$t.GetMethod('SaidaProva',$f);$c=$t.GetMethod('FaltaContato',$f);"
       "foreach($a in @(@(500,$true),@(2000,$true),@(2001,$true),@(9000,$false))){$p.Invoke($null,[object[]]@([long]$a[0],[bool]$a[1]))};"
       "foreach($a in @(@('WhatsApp',$null),@('5319 WhatsApp Business',$null),@('whatsapp','Fulano'),@('Windows PowerShell',$null))){$c.Invoke($null,[object[]]@($a[0],$a[1]))}")
    # Mais nova e pelo numero do Windows (ou pela hora), nunca pela ordem em que a ponte leu (Id).
    s+=(";$n=[Reflection.BindingFlags]'NonPublic';$tm=$t.GetNestedType('Mensagem',$n);$h=$t.GetMethod('HaMaisNova',$f);"
        "function nova($id,$win,$q){$o=[Activator]::CreateInstance($tm,$true);$tm.GetField('Id').SetValue($o,[int]$id);$tm.GetField('Win').SetValue($o,[uint32]$win);"
        "$tm.GetField('Quando').SetValue($o,[long]$q);$tm.GetField('De').SetValue($o,'A');$o};"
        "foreach($p2 in @(@(@(2,9000,100),@(1,9001,120)),@(@(1,9001,120),@(2,9000,100)))){$m=nova $p2[0][0] $p2[0][1] $p2[0][2];$x=nova $p2[1][0] $p2[1][1] $p2[1][2];"
        "$l=[Array]::CreateInstance($tm,2);$l.SetValue($m,0);$l.SetValue($x,1);$h.Invoke($null,[object[]]@($m,$l))}")
    r=subprocess.run(['powershell','-NoProfile','-Command',s],capture_output=True,encoding='oem',errors='replace',timeout=60)
    veio=r.stdout.split();quero='True True False True True True False False True False'.split()
    if veio!=quero:print('regras da ponte | FALHOU:',veio,r.stderr[:400]);sys.exit(1)
    print('prova com mensagem mais nova e nome que exige contato | CERTO')
C['regras']=regras
def parada():
    import ctypes
    p=subprocess.Popen([os.environ.get('PONTE',D/'ponte.exe'),APP],stdin=subprocess.PIPE,stdout=subprocess.PIPE,encoding='utf-8');time.sleep(6)
    def cpu():
        t=[ctypes.c_ulonglong() for _ in range(4)];ctypes.windll.kernel32.GetProcessTimes(int(p._handle),*[ctypes.byref(x) for x in t]);return (t[2].value+t[3].value)/1e7
    a=cpu();time.sleep(20);b=cpu();p.stdin.close();p.wait(5);print(f'parada: {(b-a)/20*100:.1f}% de um nucleo')
C['parada']=parada
if __name__=='__main__':
    for k in sys.argv[1:]:
        try:C[k]()
        except Exception as x:print(f'{k} | FALHOU: {type(x).__name__}: {x}');sys.exit(1)
