"""Abre o aplicativo publicado com dados inventados e fotografa cada tela que encontra."""
import os, re, subprocess, sys, time, hashlib
import xml.etree.ElementTree as ET
ADB=[os.environ['ANDROID_HOME']+'/platform-tools/adb','-s','emulator-5580']; P='com.barberflow.app'
FONTE,BOTOES=sys.argv[1],sys.argv[2]; ABA=sys.argv[3]; T0=time.time(); LIM=1100; ruim=0
def a(*x,t=120,b=False):
    try: r=subprocess.run(ADB+list(x),capture_output=True,timeout=t)
    except subprocess.TimeoutExpired: return b'' if b else ''
    return r.stdout if b else (r.stdout+r.stderr).decode('utf-8','replace').replace('\r','')
def sh(c,t=60): return a('shell',c,t=t).strip()
def diz(ok,m):
    global ruim
    print(('CERTO ' if ok else 'ERRADO ')+m,flush=True); ruim+=0 if ok else 1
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
        W,H=map(int,re.findall(r'\d+',sh('wm size'))[-2:])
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
    W,H=map(int,re.findall(r'\d+',sh('wm size'))[-2:])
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
if passo('Novo agendamento',exato=False):
    passo('Joao',exato=False); foto('06-agendar')
    for dia in ('','Amanhã'):
        if dia: passo(dia)
        h=[t for t in textos(nos()) if re.match(r'^\d\d:\d\d$',t)]
        if not h:
            W,H=map(int,re.findall(r'\d+',sh('wm size'))[-2:]); sh(f'input swipe {W//2} {int(H*.6)} {W//2} {int(H*.3)} 300'); time.sleep(1)
            h=[t for t in textos(nos()) if re.match(r'^\d\d:\d\d$',t)]
        if h: break
    print('horarios',h[:6])
    if h: passo(h[0],'07-horario-escolhido'); passo('Confirmar agendamento','08-confirmado'); time.sleep(2); foto('08-depois'); print('marcado',textos(nos())[:14])
    diz(bool(h),'marcou um horario')
cont=10; ABAS=[ABA]
for prof in (0,1,2):
    vistas_antes=len(vistas)
    if prof: vistas={k:v for k,v in vistas.items()}
    for aba in ABAS:
        if time.time()-T0>LIM: break
        if prof==0: registra(aba,base(aba))
        elif prof==1:
            N=base(aba)
            for r in list(dict.fromkeys(rot(n) for n in alvos(N))):
                if time.time()-T0>LIM: break
                anda(aba,[r],2)
    if prof==1: break
crash=sh('logcat -d -b crash'); q=crash.count(P); diz(q==0,f'travamentos {q}')
if q: print(crash[-3500:])
q=sh('logcat -d').count('ANR in '+P); diz(q==0,f'congelamentos {q}')
print('telas',len(vistas),'segundos',int(time.time()-T0)); sys.exit(1 if ruim else 0)
