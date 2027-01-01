import torch,soundfile as sf,time,sys
from make import S
from chatterbox.tts import ChatterboxTTS
m=ChatterboxTTS.from_pretrained('cpu'); torch.manual_seed(5)
for i in map(int,sys.argv[1:]):
    t=time.time(); w=m.generate(S[i][0],exaggeration=S[i][3],cfg_weight=.35,temperature=.75).squeeze(0).numpy()
    sf.write(f'l{i+1:02d}.wav',w,m.sr); print(i+1,round(len(w)/m.sr,1),'s in',round(time.time()-t),flush=True)
