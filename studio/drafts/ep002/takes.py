import torch,soundfile as sf,sys
from make import S
from chatterbox.tts import ChatterboxTTS
m=ChatterboxTTS.from_pretrained('cpu')
T={1:"Third night, it would not stop buzzing. So... I answered.",4:"Then he pointed up. At my window.",5:"And behind me, the kitchen light clicked on.",7:"He turned around. My face! But he was smiling. And I wasn't.",8:"You answered, he said. Now, we switch.",10:"The door slammed shut behind me. Locked.",12:"The clock on the corner said three fifteen.",14:"Don't. Let. Me. In."}
for i,t in T.items():
    for k in range(2):
        torch.manual_seed(20+k); w=m.generate(t,exaggeration=.5+.1*k,cfg_weight=.2,temperature=.7).squeeze(0).numpy()
        sf.write(f'l{i+1:02d}_{k}.wav',w,m.sr); print(i+1,k,round(len(w)/m.sr,1),flush=True)
