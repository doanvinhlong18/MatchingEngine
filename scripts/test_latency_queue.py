"""Infrastructure fault injection, fake model only. Run in inference project's venv."""
import math
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from fastapi.testclient import TestClient
from joint_matcher.app import Settings, create_app

def test_python_queue_full_is_429_and_does_not_overlap_inference():
    class Engine:
        manifest={"model_id":"fixture","files":{"matcher.pt":{"sha256":"fixture"}}}
        def __init__(self): self.started=threading.Event();self.release=threading.Event();self.active=0;self.maximum=0
        def warmup(self): pass
        def predict(self,groups,deadline):
            self.active+=1;self.maximum=max(self.maximum,self.active);self.started.set();self.release.wait(3)
            self.active-=1
            return [{"query_id":g.query_id,"candidate_ids":[c.id for c in g.candidates],"model_id":"fixture",
                     "checkpoint_sha256":"fixture","logits":[0]*6,"probabilities":[1/6]*6,
                     "raw_decision":"SELECT","selected_index":0,"failure_reason":None} for g in groups]
    payload={"groups":[{"query_id":"q","query":{"name":"fixture"},"candidates":[{"id":str(i),"name":str(i)} for i in range(5)]}]}
    engine=Engine();app=create_app(settings=Settings(queue_size=1),engine_factory=lambda:engine)
    with TestClient(app) as client,ThreadPoolExecutor(max_workers=2) as workers:
        first=workers.submit(client.post,"/v1/joint-match",json=payload)
        assert engine.started.wait(2)
        second=workers.submit(client.post,"/v1/joint-match",json=payload)
        deadline=time.monotonic()+2
        while app.state.queue.qsize()!=1 and time.monotonic()<deadline: time.sleep(.01)
        try:
            assert app.state.queue.qsize()==1
            assert client.post("/v1/joint-match",json=payload).status_code==429
        finally: engine.release.set()
        assert first.result(3).status_code==second.result(3).status_code==200
        assert engine.maximum==1
