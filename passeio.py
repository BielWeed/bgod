"""Abre o aplicativo publicado com dados inventados e fotografa cada tela que encontra."""
import os, re, subprocess, sys, time, hashlib
import xml.etree.ElementTree as ET
ADB=[os.environ['ANDROID_HOME']+'/platform-tools/adb','-s','emulator-5580']; P='com.barberflow.app'
FONTE,BOTOES=sys.argv[1],sys.argv[2]; ABA=sys.argv[3]; T0=time.time(); LIM=1500; ruim=0
def a(*x,t=120,b=False):
    try: r=subprocess.run(ADB+list(x),capture_output=True,timeout=t)
    except subprocess.TimeoutExpired: return b'' if b else ''
    return r.stdout if b else (r.stdout+r.stderr).decode('utf-8','replace').replace('\r','')
def sh(c,t=60): return a('shell',c,t=t).strip()
def diz(ok,m):
    global ruim
    print(('CERTO ' if ok else 'ERRADO ')+m,flush=True); ruim+=0 if ok else 1
DEITADO=False
def tam():
    m=sorted(map(int,re.findall(r'\d+',sh('wm size'))[-2:])); return m[::-1] if DEITADO else m
def nos():
    for _ in range(3):
        sh('uiautomator dump /sdcard/u.xml'); x=sh('cat /sdcard/u.xml')
        i=x.find('<hierarchy')
        try: raiz=ET.fromstring(x[i:])
        except ET.ParseError: time.sleep(1); continue
        return [n.attrib|{'filhos':[f.attrib.get('text','') for f in n.iter() if f.attrib.get('text')]} for n in raiz.iter('node')]
    return []
def cx(n): return tuple(map(int,re.findall(r'\d+',n['bounds'])))
def textos(N): return [n['text'] for n in N if n.get('text') and n['package']==P]
def tap(n): l,t,r,b=cx(n); sh(f'input tap {(l+r)//2} {(t+b)//2}'); time.sleep(1.6)
def volta(): sh('input keyevent 4'); time.sleep(1.2)
def foto(nome):
    d=a('exec-out','screencap','-p',b=True); open(f'saida/{nome}.png','wb').write(d)
def rot(n): return (n.get('text') or n.get('content-desc') or ' / '.join(n['filhos'][:2])).strip()
def achar(N,txt,exato=True): return [n for n in N if (n['text']==txt or n.get('content-desc')==txt) or (not exato and txt in (n['text']+n.get('content-desc','')))]
def abre():
    sh(f'monkey -p {P} -c android.intent.category.LAUNCHER 1'); time.sleep(6)

subprocess.run(ADB+['wait-for-device'],timeout=300)
for _ in range(150):
    if sh('getprop sys.boot_completed')=='1': break
    time.sleep(3)
diz(sh('getprop sys.boot_completed')=='1','celular ligado, Android '+sh('getprop ro.build.version.release'))
a('push','rx.zip','/data/local/tmp/rx.zip'); a('push','casos.txt','/data/local/tmp/casos.txt')
r=sh('CLASSPATH=/data/local/tmp/rx.zip app_process /data/local/tmp Rx /data/local/tmp/casos.txt'); print(r); diz('erros 0' in r,'regra da reacao no motor do Android')
sh(f'settings put system font_scale {FONTE}')
if BOTOES=='sim': print(sh('cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton')); time.sleep(4); print(sh('cmd overlay list | grep -i navbar'))
for k in ('window_animation_scale','transition_animation_scale','animator_duration_scale'): sh(f'settings put global {k} 0')
if ABA in ('FolgaFim','Digita'):
    a('root'); time.sleep(4); subprocess.run(ADB+['wait-for-device'],timeout=60)
    for c in ('settings put global auto_time 0','settings put global auto_time_zone 0','cmd alarm set-timezone America/Sao_Paulo','setprop persist.sys.timezone America/Sao_Paulo','date 122808102026.00'): print(c,'|',sh(c))
    d=sh('date'); diz('Mon Dec 28 08:1' in d,'relogio '+d)
time.sleep(12); diz('Success' in a('install','apk/android-app-release.apk',t=300),'instalado')
sh('logcat -c'); sh('logcat -b crash -c'); abre(); time.sleep(12)
print(sh('dumpsys window | grep -iE "navigationBars|type=nav" | head -4')); N=nos(); print('abertura',textos(N)[:12]); foto('00-abertura')
ABAS=['Hoje','Agenda','Clientes','Barbearia']; vistas={}; cont=1
EVITA=re.compile(r'^(Hoje|Agenda|Clientes|Barbearia|Voltar|Fechar|Cancelar)$')
def chave(N): return hashlib.md5('|'.join(sorted(set(re.sub(r'\d','#',t) for t in textos(N)))).encode()).hexdigest()
def registra(caminho,N):
    """Fotografa tela nova, rola ate o fim e devolve se e nova."""
    global cont
    k=chave(N)
    if k in vistas or not textos(N): return False
    nome=f'{cont:02d}-'+re.sub(r'[^A-Za-z0-9]+','_',caminho)[-60:]; vistas[k]=nome; cont+=1; foto(nome)
    print('TELA',nome,'|',' · '.join(textos(N))[:170],flush=True)
    if any(n.get('scrollable')=='true' for n in N):
        W,H=tam()
        for _ in range(4): sh(f'input swipe {W//2} {int(H*.72)} {W//2} {int(H*.25)} 250')
        time.sleep(1); foto(nome+'-fim'); vistas[chave(nos())]=nome
        for _ in range(6): sh(f'input swipe {W//2} {int(H*.3)} {W//2} {int(H*.8)} 200')
        time.sleep(1)
    return True
def base(aba):
    for _ in range(5):
        N=nos()
        if N and all(n['package']!=P for n in N if n['package']!='com.android.systemui'): volta(); abre(); continue
        for s in ('Sair sem salvar','Descartar','Agora não'):
            q=achar(N,s)
            if q: tap(q[0]); N=nos()
        q=[n for n in achar(N,aba) if cx(n)[1]>max(cx(m)[3] for m in N)*0.8]
        if q: tap(q[-1]); return nos()
        volta()
    sh(f'am force-stop {P}'); abre(); N=nos(); q=achar(N,aba)
    if q: tap(q[-1])
    return nos()
def alvos(N): return [n for n in N if n['clickable']=='true' and n['package']==P and n.get('enabled')=='true' and rot(n) and not EVITA.match(rot(n))]
def anda(aba,trilha,prof):
    """Repete a trilha a partir da aba e abre cada botao que ainda nao abriu."""
    N=base(aba)
    for r in trilha:
        q=[n for n in alvos(N) if rot(n)==r]
        if not q: return
        tap(q[0]); N=nos()
    if not registra('_'.join([aba]+trilha),N) and trilha: return
    if prof==0: return
    for r in list(dict.fromkeys(rot(n) for n in alvos(N))):
        if time.time()-T0>LIM: print('TEMPO'); return
        anda(aba,trilha+[r],prof-1)
def acha_rolando(txt,exato=True,voltas=6):
    W,H=tam()
    for i in range(voltas):
        N=nos(); q=[n for n in achar(N,txt,exato) if cx(n)[3]-cx(n)[1]>20 and cx(n)[3]<H*.93]
        if q: return q[0]
        sh(f'input swipe {W//2} {int(H*.62)} {W//2} {int(H*.38)} 300'); time.sleep(1)
def passo(txt,nome=None,exato=True):
    n=acha_rolando(txt,exato)
    if n is None: diz(False,f'nao achei {txt}'); foto('falta-'+re.sub(r'[^A-Za-z0-9]+','_',txt)); return False
    tap(n)
    if nome: foto(nome)
    return True
# dados inventados: um servico e um profissional
time.sleep(5); N=base('Barbearia')
for _ in range(8):
    if len([n for n in nos() if 'Adicionar' in n['text']])>=2: break
    time.sleep(3)
for lugar,campo,botao in ((0,'Corte','Adicionar serviço'),(1,'Rafael','Adicionar profissional')):
    q=achar(nos(),'Adicionar',False); q=[n for n in q if 'Adicionar' in n['text']]
    if len(q)<=lugar: diz(False,'botao Adicionar '+campo); continue
    tap(q[lugar]); N=nos(); e=[n for n in N if n['class'].endswith('EditText')]; foto(f'0{lugar+1}-janela-{campo}')
    if not e: diz(False,'campo de '+campo); continue
    tap(e[0]); sh(f'input text {campo}'); time.sleep(1); foto(f'0{lugar+1}-teclado-{campo}'); volta()
    q=achar(nos(),botao)
    if not q: diz(False,'botao '+botao+' nao aparece com o teclado fechado'); continue
    tap(q[-1]); time.sleep(2); diz(campo in textos(nos()),'cadastrou '+campo)
# jornada, cliente e um horario marcado
base('Barbearia')
if passo('Rafael','03-jornada'):
    for d in ('Seg','Ter','Qua','Qui','Sex','Sáb','Dom'): passo(d)
    passo('Salvar jornada','04-jornada-salva'); time.sleep(2); print('jornada',textos(nos())[-8:]); foto('04-jornada-depois')
base('Clientes')
if passo('Cadastrar à mão'):
    e=[n for n in nos() if n['class'].endswith('EditText')]
    if len(e)<2: diz(False,'campos do cliente')
    else:
        tap(e[0]); sh('input text Joao'); time.sleep(1); foto('05-cliente-teclado'); volta(); e=[n for n in nos() if n['class'].endswith('EditText')]
        tap(e[1]); sh('input text 34999990000'); time.sleep(1); volta(); passo('Adicionar cliente'); time.sleep(2); diz('Joao' in ' '.join(textos(nos())),'cadastrou Joao')
base('Hoje')
if passo('Novo agendamento'):
    passo('Joao',exato=False); foto('06-agendar')
    for dia in ('','Amanhã'):
        if dia: passo(dia)
        h=[t for t in textos(nos()) if re.match(r'^\d\d:\d\d$',t)]
        if not h:
            W,H=tam(); sh(f'input swipe {W//2} {int(H*.6)} {W//2} {int(H*.3)} 300'); time.sleep(1)
            h=[t for t in textos(nos()) if re.match(r'^\d\d:\d\d$',t)]
        if h: break
    print('horarios',h[:6])
    if h: passo(h[0],'07-horario-escolhido'); passo('Confirmar agendamento','08-confirmado'); time.sleep(2); foto('08-depois'); print('marcado',textos(nos())[:14])
    diz(bool(h),'marcou um horario')
cont=10; NOMES=['Ana Souza','Bruno Lima','Carla Dias','Diego Alves','Elisa Rocha','Fabio Nunes','Gustavo de Oliveira Santos Pereira','Helena Prado','Igor Matos','Julia Reis','Fornecedor de produtos para barbearia Central','Mae','Pai','Zeca']
def linha(uri,**k): return sh('content insert --uri content://com.android.contacts/'+uri+' '+' '.join(f"--bind {a}:{b}" for a,b in k.items()))
def rola_e_fotografa(nome,vezes=6):
    """Fotografa a tela e cada pedaco dela ate o fim."""
    W,H=tam(); ant=None
    for i in range(vezes):
        N=nos(); t='|'.join(textos(N))
        if t==ant: break
        ant=t; foto(f'{nome}-{i}'); print('TELA',f'{nome}-{i}','|',' · '.join(textos(N))[:260],flush=True)
        sh(f'input swipe {W//2} {int(H*.66)} {W//2} {int(H*.36)} 400'); time.sleep(1.2)
def topo():
    W,H=tam()
    for _ in range(8): sh(f'input swipe {W//2} {int(H*.35)} {W//2} {int(H*.75)} 150')
    time.sleep(1)
if ABA=='Contatos':
    a('root'); time.sleep(4); subprocess.run(ADB+['wait-for-device'],timeout=60)
    for k,n in enumerate(NOMES,1):
        linha('raw_contacts',account_type='n:',account_name='n:')
        q=re.findall(r'_id=(\d+)',sh('content query --uri content://com.android.contacts/raw_contacts --projection _id')); d=q[-1] if q else str(k)
        linha('data',raw_contact_id='i:'+d,mimetype='s:vnd.android.cursor.item/name',data1="s:'"+n+"'")
        linha('data',raw_contact_id='i:'+d,mimetype='s:vnd.android.cursor.item/phone_v2',data1=f's:349888800{k:02d}',data2='i:2')
    print('contatos no celular',sh('content query --uri content://com.android.contacts/contacts --projection display_name').count('Row:'))
    base('Clientes'); passo('Trazer dos contatos','10-trazer'); rola_e_fotografa('10-trazer',3)
    passo('Continuar'); time.sleep(3); foto('11-permissao'); N=nos()
    for t in ('Permitir','Allow','PERMITIR','ALLOW'):
        q=achar(N,t)
        if q: tap(q[0]); break
    time.sleep(4); topo(); rola_e_fotografa('12-lista',6); topo()
    def na_linha(nome,botao):
        """Toca no botao que esta na mesma altura do nome."""
        q=acha_rolando(nome,exato=False)
        if q is None: diz(False,'nao achei '+nome); return
        y=(cx(q)[1]+cx(q)[3])//2; b=[n for n in achar(nos(),botao) if abs((cx(n)[1]+cx(n)[3])//2-y)<90]
        diz(bool(b),f'{botao} na linha de {nome}')
        if b: tap(min(b,key=lambda n:abs((cx(n)[1]+cx(n)[3])//2-y)))
    na_linha('Ana Souza','Cliente'); na_linha('Bruno Lima','Cliente'); foto('13-dois-clientes'); na_linha('Fornecedor','Bloquear'); na_linha('Gustavo','Cliente'); foto('14-escolhidos')
    print('rodape',textos(nos())[-6:]); passo('Salvar escolhas'); time.sleep(3); rola_e_fotografa('16-resultado',3); print('resultado',textos(nos()))
    N=nos(); q=achar(N,'Ver clientes')
    if q: tap(q[0])
    else: volta()
    base('Clientes'); topo(); rola_e_fotografa('17-clientes',4); topo(); t=' '.join(textos(nos()))
    for n in ('Ana Souza','Bruno Lima'): diz(n in t or acha_rolando(n,exato=False) is not None,n+' virou cliente')
    topo(); passo('Bloqueados','18-bloqueados'); diz(any('Fornecedor' in x for x in textos(nos())),'fornecedor ficou bloqueado'); print('bloqueados',textos(nos()))
    q=achar(nos(),'Fornecedor',False)
    if q: tap(q[0]); foto('19-ficha-bloqueado'); print('ficha bloqueado',textos(nos()))
elif ABA=='Ficha':
    base('Clientes'); q=acha_rolando('Joao',exato=False); tap(q); time.sleep(1); foto('10-ficha'); passo('Editar','11-editar'); print('editar',textos(nos()))
    e=[n for n in nos() if n['class'].endswith('EditText')]
    for k,c in enumerate(e): tap(c); time.sleep(1); foto(f'12-editar-teclado-{k}'); volta()
    N=nos(); print('botoes',[rot(n) for n in alvos(N)]); rola_e_fotografa('13-editar',3)
    e=[n for n in nos() if n['class'].endswith('EditText')]
    if e: tap(e[0]); sh('input keyevent 123'); sh('input text Silva'); volta(); foto('14-nome-novo')
    q=[n for n in alvos(nos()) if 'Salvar' in rot(n)]; diz(bool(q),'achou o botao de salvar')
    if q: tap(q[0]); time.sleep(2); foto('15-salvo'); print('salvo',textos(nos()))
    base('Clientes'); topo(); diz('JoaoSilva' in ' '.join(textos(nos())),'nome novo na lista'); foto('16-lista')
    base('Agenda'); foto('17-agenda'); q=achar(nos(),'JoaoSilva',False); diz(bool(q),'nome novo na agenda')
    if q: tap(q[0]); time.sleep(1); rola_e_fotografa('18-agendamento',3); print('botoes',[rot(n) for n in alvos(nos())])
elif ABA=='Digita':
    base('Barbearia'); passo('Rafael'); time.sleep(1); topo(); q=acha_rolando('Folgas e bloqueios',exato=False,voltas=14); tap(q); q=acha_rolando('Dia inteiro',voltas=8); tap(q)
    K={'1':(140,1770),'2':(405,1770),'4':(140,1910),'0':(405,2205)}; from collections import Counter; R={}
    def abre_fim():
        for _ in range(4):
            q=acha_rolando('Fim',voltas=3)
            if q: tap(q)
            for _ in range(6):
                N=nos()
                if achar(N,'Selecionar') and 'mInputShown=true' in sh('dumpsys input_method | grep -m1 mInputShown'): time.sleep(.6); return True
                time.sleep(1)
        return False
    MODOS={'comando-unico':lambda h:f'input text {h}','teclas-juntas':lambda h:'input keyevent '+' '.join(str(7+int(c)) for c in h)}
    for ms in (0,60,120,250,500): MODOS[f'dedo-{ms}ms']=lambda h,ms=ms:'; '.join(['a=$(date +%s%N)',f'input tap {K[h[0]][0]} {K[h[0]][1]}','b=$(date +%s%N)']+([f'sleep {ms/1000}'] if ms else [])+[f'input tap {K[h[1]][0]} {K[h[1]][1]}','c=$(date +%s%N)','echo intervalo $(( (c-b)/1000000 ))'])
    for m,f in MODOS.items():
        for h in ('12','10','14','20','21')*2:
            if time.time()-T0>LIM: print('TEMPO'); break
            if not abre_fim(): R.setdefault(m,[]).append('nao abriu'); foto('nao-abriu'); volta(); continue
            o=sh(f(h)); time.sleep(1.2); T=textos(nos()); v=next((t for t in T if t.startswith('Vai ficar')),'?'); ok=v==f'Vai ficar {h}:00'
            R.setdefault(m,[]).append('certo' if ok else f'{h}>{v[10:]}'); print(m,h,v,o.split('\n')[-1],flush=True)
            if not ok: foto(f'erro-{m}-{h}')
            q=achar(nos(),'Cancelar')
            if q: tap(q[-1])
    for m,v in R.items(): print('RESUMO',m,dict(Counter(v)))
    for ms in (120,250,500): diz(set(R.get(f'dedo-{ms}ms',['x']))=={'certo'},f'dedo a {ms} ms')
elif ABA=='FolgaFim':
    HM=re.compile(r'^\d\d:\d\d$')
    def abre_folgas():
        base('Barbearia'); passo('Rafael'); time.sleep(1); topo()
        if acha_rolando('Salvar bloqueio',voltas=14) is None:
            topo(); q=acha_rolando('Folgas e bloqueios',exato=False,voltas=14)
            if q is None: diz(False,'secao de folgas'); return
            tap(q); acha_rolando('Salvar bloqueio',voltas=8)
    def fim():
        W,H=tam()
        for _ in range(3): sh(f'input swipe {W//2} {int(H*.66)} {W//2} {int(H*.3)} 300')
        time.sleep(1)
    def livres(nome):
        # soma os horarios livres de cada pedaco da tela de agendar, dia de hoje
        base('Hoje'); passo('Novo agendamento'); passo('Joao',exato=False); time.sleep(1); achou=set(); W,H=tam()
        for i in range(4):
            foto(f'{nome}-{i}'); T=textos(nos()); achou|={t for t in T if HM.match(t)}; print('TELA',f'{nome}-{i}','|',' · '.join(T)[:420])
            sh(f'input swipe {W//2} {int(H*.66)} {W//2} {int(H*.4)} 400'); time.sleep(1.2)
        return sorted(achou)
    def salva(nome):
        passo('Salvar bloqueio'); time.sleep(2); foto(nome+'-pergunta'); T=textos(nos()); print(nome,T); diz('Salvar bloqueio?' in T and any('1 cliente' in t for t in T),nome+': avisou do cliente marcado')
        q=achar(nos(),'Confirmar')
        if q: tap(q[-1])
        time.sleep(1); foto(nome+'-salvo'); print(nome,'salvo',textos(nos())); time.sleep(5); fim(); foto(nome+'-lista'); T=textos(nos()); print(nome,'lista',T); diz('Nenhuma folga ou bloqueio cadastrado.' not in T,nome+': apareceu na lista')
    def tira(nome):
        abre_folgas(); fim(); q=achar(nos(),'Remover bloqueio')
        diz(bool(q),nome+': botao de remover')
        if not q: return
        tap(q[-1]); foto(nome+'-pergunta'); print(nome,textos(nos())); q=achar(nos(),'Remover')
        if q: tap(q[-1])
        time.sleep(6); fim(); foto(nome+'-depois'); diz('Nenhuma folga ou bloqueio cadastrado.' in textos(nos()),nome+': lista vazia de novo')
    antes=livres('10-antes'); print('livres antes',antes); diz(len(antes)>5,'ha horarios antes da folga')
    abre_folgas(); salva('11-dia')
    for aba in ('Hoje','Agenda'): base(aba); topo(); rola_e_fotografa('12-'+aba,4)
    l=livres('13-na-folga'); diz(not l,f'nenhum horario no dia da folga {l}')
    tira('14-tira'); l=livres('15-voltou'); diz(l==antes,f'horarios voltaram {l}')
    abre_folgas(); q=acha_rolando('Dia inteiro',voltas=2)
    if q: tap(q)
    fim(); passo('Fim'); time.sleep(1); foto('16-relogio'); N=nos(); print('relogio',[(n['text'],n.get('content-desc')) for n in N if n['package']==P][:60])
    # o mostrador aceita toque: 12 fica no alto do anel de dentro ou de fora; tenta pela etiqueta e confere no texto
    q=[n for n in N if re.match(r'^12\b',n.get('content-desc') or '') or n['text']=='12']; print('doze',[(n['text'],n.get('content-desc'),n['bounds']) for n in N if n['text'].isdigit()])
    if not q: sh('input text 12'); time.sleep(1); foto('17-digitado'); print('digitado',textos(nos()))
    if q: tap(q[-1]); foto('17-doze')
    T=textos(nos()); diz(any('12:00' in t for t in T) or '12' in T,f'relogio em 12:00 {T[-8:]}')
    passo('Selecionar'); foto('18-periodo'); print('periodo',textos(nos())); salva('19-manha')
    l=livres('20-na-manha'); diz(bool(l) and all(t>='12:00' for t in l) and l==[t for t in antes if t>='12:00'],f'so sobra a tarde {l}')
    base('Agenda'); topo(); rola_e_fotografa('21-agenda',4)
elif ABA=='Folgas':
    def abre_folgas():
        base('Barbearia'); passo('Rafael'); time.sleep(1); topo()
        if acha_rolando('Salvar bloqueio',voltas=14) is None:
            topo(); q=acha_rolando('Folgas e bloqueios',exato=False,voltas=14)
            if q is None: diz(False,'secao de folgas'); return
            tap(q)
    abre_folgas(); rola_e_fotografa('10-folgas',3); passo('Salvar bloqueio'); time.sleep(2); foto('11-dia-salvo'); rola_e_fotografa('11-dia-salvo',3); print('dia salvo',textos(nos()))
    abre_folgas(); q=[n for n in nos() if n.get('checkable')=='true' and n['package']==P]; print('caixas',len(q))
    q=acha_rolando('Dia inteiro',voltas=2)
    if q: tap(q)
    time.sleep(1); rola_e_fotografa('12-periodo',3); print('periodo',textos(nos())); print('botoes',[rot(n) for n in alvos(nos())])
    base('Hoje'); passo('Novo agendamento'); passo('Joao',exato=False); time.sleep(1); rola_e_fotografa('13-agendar-na-folga',3); print('agendar na folga',textos(nos()))
else:
    sh('settings put system accelerometer_rotation 0'); sh('settings put system user_rotation 1'); time.sleep(4); DEITADO=True; print('medidas',tam())
    for aba in ABAS:
        q=achar(nos(),aba)
        if q: tap(q[-1])
        time.sleep(1); rola_e_fotografa('10-deitado-'+aba,6); topo()
    for k,(aba,b) in enumerate((('Hoje','Novo agendamento'),('Barbearia','Rafael'),('Clientes','Joao'),('Clientes','Novo cliente'),('Clientes','Trazer dos contatos'))):
        q=achar(nos(),aba)
        if q: tap(q[-1])
        time.sleep(1); topo(); q=acha_rolando(b,exato=False,voltas=6)
        if q is None: diz(False,'deitado: nao achei '+b); continue
        tap(q); time.sleep(1); rola_e_fotografa(f'2{k}-deitado-{b}',7); print('botoes',b,[rot(n) for n in alvos(nos())]); e=[n for n in nos() if n['class'].endswith('EditText')]
        if e: tap(e[0]); time.sleep(1); foto(f'2{k}-teclado'); volta()
        volta(); q=achar(nos(),'Sair sem salvar')
        if q: tap(q[0])
crash=sh('logcat -d -b crash'); q=crash.count(P); diz(q==0,f'travamentos {q}')
if q: print(crash[-3500:])
q=sh('logcat -d').count('ANR in '+P); diz(q==0,f'congelamentos {q}')
print('fotos',len(os.listdir('saida')),'segundos',int(time.time()-T0)); sys.exit(1 if ruim else 0)
