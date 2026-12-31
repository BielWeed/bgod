import subprocess,json,threading,time,sys
APP='Windows PowerShell';t0=time.time();P=lambda *a:print(round(time.time()-t0,2),*a,flush=True)
f=subprocess.Popen(['saida/avisos-de-mentira.exe'],stdin=subprocess.PIPE,stdout=subprocess.PIPE,encoding='utf-8')
def av(**d):f.stdin.write(json.dumps(d)+'\n');f.stdin.flush()
K={}
def show(k,de,texto,tag=None):
    d=dict(op='show',k=k,de=de,texto=texto)
    if tag:d['tag']=tag
    K[texto]=k;P('MOSTRA',k,de,repr(texto[:30]));av(**d)
def le_f():
    for l in f.stdout:P('   CHEGOU NO APP',l.strip()[:160])
threading.Thread(target=le_f,daemon=True).start()
try:
    p=subprocess.Popen(['saida/ponte.exe',APP],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.PIPE,encoding='utf-8')
    pronto=threading.Event();semresp={'a'}
    def resp(m):
        time.sleep(1);p.stdin.write(json.dumps({'t':'resp','id':m['id'],'texto':f"R{m['id']}"})+'\n');p.stdin.flush();P('PEDI RESPOSTA id',m['id'])
    def le_p():
        for l in p.stdout:
            m=json.loads(l);P('PONTE',{k:(v[:30] if isinstance(v,str) else v) for k,v in m.items() if k!='quando'},'quando',m.get('quando'))
            if m['t']=='pronto':pronto.set()
            if m['t']=='msg' and not m['antiga'] and m['texto'] not in semresp:threading.Thread(target=resp,args=(m,),daemon=True).start()
    def le_e():
        for l in p.stderr:
            P('      .',l.strip()[:600])
            if ' HIDE ' in l:av(op='hide',k=K[l.strip().split(' HIDE ')[1]])
    threading.Thread(target=le_p,daemon=True).start();threading.Thread(target=le_e,daemon=True).start()
    assert pronto.wait(25)
    show(1,'Ana','n1');time.sleep(5.5)
    show(2,'Edu','tarde 0');time.sleep(5.5)
    show(3,'Bia','n2');time.sleep(5.5)
    show(4,'Edu','tarde 100');time.sleep(5.5)
    show(5,'Caio','n3');time.sleep(5.5)
    show(6,'Edu','tarde 250');time.sleep(5.5)
    show(7,'Duda','n4');time.sleep(5.5)
    show(8,'Eva','n5');time.sleep(5.5)
    out=subprocess.run(['powershell','-NoProfile','-Command',f"$x=Get-Process -Id {p.pid}; 'CPU ponte s: '+[math]::Round($x.CPU,1)+' memoria MB: '+[math]::Round($x.WorkingSet64/1MB)+' vivo s: '+[math]::Round(((Get-Date)-$x.StartTime).TotalSeconds)"],capture_output=True,text=True).stdout;P(out.strip())
    p.stdin.close();p.wait(5)
finally:
    f.stdin.close()
    try:f.wait(8)
    except Exception:f.kill()
    if 'p' in globals() and p.poll() is None:p.kill()
