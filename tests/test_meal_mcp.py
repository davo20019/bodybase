"""Exercise two clients via the public stdio transport. All data is generated."""
import base64
import io
import json
import queue
import subprocess
import sys
import threading
import uuid

import pytest

from pulse_insights import meal_store, meals

pytest.importorskip("mcp")
Image = pytest.importorskip("PIL.Image")

SERVER = """
import sys
from pathlib import Path
from bodyreadout import ai, cli, meal_mcp, watch
watch.FOLDER = Path(sys.argv[1])/'sessions'
ai.CHECK = ai.GATHER = meal_mcp.CHECK_SECONDS = .1
sys.argv = ['bodyreadout','mcp', *sys.argv[2:]]
cli.main()
"""


class Client:
    def __init__(self, home, enable=True):
        self.p = subprocess.Popen([sys.executable,'-c',SERVER,str(home),*(['--meal-analysis'] if enable else [])],stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,text=True)
        self.lines = queue.Queue()
        self.events = queue.Queue()
        self.index = 0
        threading.Thread(target=self.read,daemon=True).start()
        self.send('initialize',dict(protocolVersion='2025-06-18',capabilities={},
                  clientInfo=dict(name='synthetic-test',version='1')))
        self.send('notifications/initialized')

    def read(self):
        for line in self.p.stdout:
            message=json.loads(line)
            (self.lines if 'id' in message else self.events).put(message)

    def send(self,method,params=None):
        msg=dict(jsonrpc='2.0',method=method,params=params or {})
        if not method.startswith('notifications/'):
            self.index+=1
            msg['id']=self.index
        self.p.stdin.write(json.dumps(msg)+'\n')
        self.p.stdin.flush()
        if 'id' in msg:
            answer=self.lines.get(timeout=12)
            assert answer['id']==self.index
            return answer['result']

    def call(self,name,**args):
        return self.send('tools/call',dict(name=name,arguments=args))

    def close(self):
        self.p.stdin.close()
        assert self.p.wait(timeout=12)==0


def test_agent_handoff(tmp_path):
    one, two = Client(tmp_path), Client(tmp_path)
    uri={'uri':'bodyreadout://meals/pending'}
    try:
        tools=one.send('tools/list')['tools']
        names = {x['name'] for x in tools}
        assert {'training_summary', 'blood_sugar', 'meal_glucose'} <= names
        assert names & MEAL_TOOLS == MEAL_TOOLS
        arrivals = {'uri':'bodyreadout://arrivals'}
        assert one.send('resources/subscribe',arrivals)=={}
        assert one.send('resources/subscribe',uri)=={}
        assert one.send('resources/unsubscribe',arrivals)=={}
        img=io.BytesIO()
        Image.new('RGB',(64,64),'yellow').save(img,'JPEG')
        key=str(uuid.uuid4())
        doc=dict(id=key,kind='meal-v1',at=1670000000000,note='secret test note',
                 jpeg=base64.b64encode(img.getvalue()).decode())
        meal_store.store(tmp_path,doc)
        assert one.events.get(timeout=10)['params']==uri
        event=one.send('resources/read',uri)
        assert json.loads(event['contents'][0]['text'])==dict(pending=1)
        rows=one.call('list_pending_meals')['structuredContent']
        assert rows==dict(total=1,meals=[dict(meal_id=key,at=doc['at'])])
        args=dict(meal_id=key,token=one.call('claim_meal',meal_id=key)['structuredContent']['token'])
        assert two.call('claim_meal',meal_id=key)['isError']
        assert two.call('get_meal_photo',meal_id=key,token='wrong')['isError']
        assert one.call('release_meal',**args)['structuredContent']['released']
        token=two.call('claim_meal',meal_id=key)['structuredContent']['token']
        assert one.call('get_meal_photo',**args)['isError']
        media=two.call('get_meal_photo',meal_id=key,token=token)['content']
        assert len(media)==1 and media[0]['type']=='image' and media[0]['mimeType']=='image/jpeg'
        assert base64.b64decode(media[0]['data'])==(tmp_path/'meals'/key/'photo.jpg').read_bytes()
        result=dict(food='Fruit',ingredients=['banana'],portion='one',confidence='medium',
                    kcal=105,carbs_g=27,fat_g=0,protein_g=1,fiber_g=None)
        submission=dict(meal_id=key,token=token,agent='tester',model='fixture',nutrition=result)
        for bad in (dict(kcal=-1),dict(protein_g=True),dict(photo='bad'),dict(ingredients=['a'*101])):
            rejected=two.call('save_meal_analysis',**dict(submission,nutrition=dict(result,**bad)))
            assert rejected['isError']
        ack=two.call('save_meal_analysis',**submission)
        assert ack['structuredContent']==dict(saved=True,meal_id=key,duplicate=False)
        assert two.call('save_meal_analysis',**submission)['structuredContent']['duplicate']
        assert two.call('save_meal_analysis',**dict(submission,agent='different'))['isError']
        assert one.call('list_pending_meals')['structuredContent']['total']==0
        assert two.call('get_meal_photo',meal_id=key,token=token)['isError']
        report=meals.history(tmp_path)
        assert report['meals'][0]['nutrition']==result
        assert doc['note'] not in str(report) and token not in str(report)
        assert one.send('resources/unsubscribe',uri)=={}
    finally:
        one.close()
        two.close()


def test_several_photos_with_note(tmp_path):
    client=Client(tmp_path)
    try:
        jpegs=[]
        for color in ('red','blue'):
            img=io.BytesIO()
            Image.new('RGB',(64,64),color).save(img,'JPEG')
            jpegs.append(base64.b64encode(img.getvalue()).decode())
        for kind,note,types in (('meal-v2','half left, "extra" cheese',['image','image','text']),('meal-v2','',['image','image'])):
            key=str(uuid.uuid4())
            meal_store.store(tmp_path,dict(id=key,kind=kind,at=1670000000000,note=note,jpegs=jpegs))
            token=client.call('claim_meal',meal_id=key)['structuredContent']['token']
            content=client.call('get_meal_photo',meal_id=key,token=token)['content']
            assert [c['type'] for c in content]==types
            if note:
                assert json.loads(content[-1]['text'])==dict(owner_note=note)
    finally:
        client.close()


MEAL_TOOLS = {'list_pending_meals','claim_meal','get_meal_photo','release_meal','save_meal_analysis'}


def test_default_is_read_only(tmp_path):
    client = Client(tmp_path, enable=False)
    try:
        names = {tool['name'] for tool in client.send('tools/list')['tools']}
        assert {'training_summary', 'meal_glucose'} <= names
        assert not names & MEAL_TOOLS
        uris = {item['uri'] for item in client.send('resources/list')['resources']}
        assert 'bodyreadout://arrivals' in uris and 'bodyreadout://meals/pending' not in uris
    finally:
        client.close()
