from pathlib import Path
import base64,sys,tempfile,subprocess,time,os,json,uuid,shutil,queue,threading
from pulse_insights import meal_store,meals
import io, argparse
from PIL import Image
here=Path(__file__).resolve().parent
parser=argparse.ArgumentParser()
mode=parser.add_mutually_exclusive_group(required=True)
mode.add_argument('--off',action='store_true')
mode.add_argument('--live-provider',type=Path,help='Explicitly send a generated image using this AIDaemon configuration')
args=parser.parse_args()
photo=io.BytesIO()
Image.new('RGB',(128,128),'gray').save(photo,format='JPEG')
with tempfile.TemporaryDirectory() as tmp:
 t=Path(tmp)
 agent=t/'test-agent'
 a=t if args.off else args.live_provider.resolve()
 shutil.copy2(here/('ci/target/debug/relay-check' if args.off else 'target/debug/aidaemon-bodyreadout-meals'),agent)
 if not args.off: (t/'allow-chatgpt-photos').touch()
 server=t/'test-mcp'
 server.write_text('#!'+sys.executable+'''
from pathlib import Path
from bodyreadout import watch,cli,ai,meal_mcp
watch.FOLDER=Path(__file__).parent/'sessions'
ai.CHECK,ai.GATHER,meal_mcp.CHECK_SECONDS=.2,.3,.2
cli.main()
''')
 server.chmod(0o700)
 doc=dict(kind='meal-v1',id=str(uuid.uuid4()),at=int(time.time()*1000),note='private-test-note',jpeg=base64.b64encode(photo.getvalue()).decode())
 p=subprocess.Popen([agent,a,server],cwd=t,stdout=subprocess.PIPE,stdin=subprocess.PIPE,stderr=subprocess.PIPE,env=dict(os.environ,BODYREADOUT_HOME=tmp,BODYREADOUT_HEALTH_HOME=tmp),text=True)
 lines=queue.Queue()
 threading.Thread(target=lambda:[lines.put(json.loads(x)) for x in p.stdout],daemon=True).start()
 events=[]
 def send(method,params={},id=1):
  p.stdin.write(json.dumps(dict(jsonrpc='2.0',method=method,params=params,**({'id':id} if id else {})))+'\n')
  p.stdin.flush()
  if not id:return
  while True:
   msg=lines.get(timeout=20)
   if 'id' in msg:
    assert msg['id']==id and 'result' in msg
    return msg['result']
   events.append(msg)
 try:
  send('initialize',dict(protocolVersion='2025-06-18',capabilities={},clientInfo={'name':'agent','version':'1'}))
  send('notifications/initialized',id=None)
  tools={x['name'] for x in send('tools/list')['tools']}
  assert {'list_pending_meals','training_summary','meal_glucose','blood_sugar'} <= tools
  assert not {'get_meal_photo','claim_meal','save_meal_analysis','release_meal'} & tools
  assert send('tools/call',dict(name='get_meal_photo',arguments={}))['isError']
  for key in ['arrivals','meals/pending']:
   assert send('resources/subscribe',dict(uri='bodyreadout://'+key))=={}
  time.sleep(1)
  meal_store.store(t,doc)
  (t/'glucose').mkdir()
  (t/'glucose/1.json').write_text(json.dumps(dict(kind='glucose-v1',mg_dl=111,at=doc['at'],when='before_meal',source='manual')))
  path=t/'meals'/doc['id']
  if args.off:
   time.sleep(3)
   assert not (path/'claim.json').exists() and not (path/'analysis.json').exists()
   assert len(meal_store.pending(t))==1
   assert send('resources/read',dict(uri='bodyreadout://latest/blood_sugar'))['contents']
   print('Private mode leaves photo pending and health resources available')
   sys.exit(0)
  for _ in range(100):
   time.sleep(1)
   assert send('resources/read',dict(uri='bodyreadout://latest/blood_sugar'))['contents']
   if (path/'analysis.json').exists() and len({e['params']['uri'] for e in events})>=2:break
  assert {e['params']['uri'] for e in events}=={'bodyreadout://arrivals','bodyreadout://meals/pending'}
  result=json.loads((path/'analysis.json').read_text())
  assert result['agent']=='AIDaemon' and 'private-test-note' not in str(result)
  assert len(meals.history(t)['meals'])==1 and not meal_store.pending(t)
  print('Shared session, tools',len(tools),'both notifications, one result',result['nutrition']['food'][:45],result['model'],flush=True)
 finally:
  p.stdin.close()
  p.wait(timeout=10)
  print('Exit',p.returncode,'Agent errors',p.stderr.read().count('deferred'))
