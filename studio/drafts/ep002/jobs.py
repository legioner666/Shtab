"""Завдання для відеостудії: малюнки (Z-Image) і рух (LTX) одним запуском."""
import json,sys,os
from make import S,H,STYLE
M=[ # рух кожної сцени
"The red light on the intercom blinks fast and the intercom shakes from a loud buzz. In the background the man flinches and takes one step back. Slow push-in.",
"His finger pushes the button, his hand trembles, a drop of sweat runs down his cheek, he swallows and leans his ear closer. His mouth stays closed.",
"His eyes snap even wider, he jerks back from the intercom, breathing fast, red light flickers over his face. He does not speak.",
"Heavy rain pours. The man looks up at the camera and slowly shakes his head left and right, no, no, shivering from cold. Camera does not move.",
"Heavy rain. The man raises his arm higher and points up at the lit window, his wet shirt flaps in the wind. In the window a dark silhouette steps into view.",
"The man breathes fast, then slowly turns his head to look back over his shoulder at the bright kitchen door. The kitchen light flickers.",
"The man at the sink slowly lifts the glass and drinks, his head tips back, then he stops and freezes completely. Slow push-in through the dark doorway.",
"His smile slowly grows wider and wider, his head tilts to the side, the white reflection slides across his glasses. He does not speak.",
"He walks toward the camera step by step, his hand reaches closer and closer until the fingers almost cover the lens. He keeps smiling.",
"The man runs down the stairs very fast, legs and arms moving, he looks back over his shoulder in panic, the camera follows him down.",
"Heavy rain. He yanks the door handle with both hands again and again, the door does not open, he bangs his fist on it.",
"His finger jabs the intercom button again and again, fast, water streams down his face, he looks up and back at the button. He does not speak.",
"Rain falls, fog drifts, the clock light flickers, the man slowly raises his head to look at the clock and takes a step back.",
"He leans closer to the speaker and suddenly freezes, his eyes slowly widen in horror, water drips from his hair. His mouth stays closed.",
"He stares up into the camera and slowly shakes his head left and right, tears and rain on his face, lips trembling. Very slow push-in.",
]
def picture(i,dm,te,size=(768,1344)):
    p=f"{STYLE} The main character is {H} {S[i][1]}"
    return {"1":{"class_type":"UNETLoader","inputs":{"unet_name":dm,"weight_dtype":"default"}},
     "2":{"class_type":"CLIPLoader","inputs":{"clip_name":te,"type":"lumina2","device":"default"}},
     "3":{"class_type":"VAELoader","inputs":{"vae_name":"ae.safetensors"}},
     "4":{"class_type":"CLIPTextEncode","inputs":{"clip":["2",0],"text":p}},
     "5":{"class_type":"ConditioningZeroOut","inputs":{"conditioning":["4",0]}},
     "6":{"class_type":"EmptySD3LatentImage","inputs":{"width":size[0],"height":size[1],"batch_size":1}},
     "7":{"class_type":"ModelSamplingAuraFlow","inputs":{"model":["1",0],"shift":3.0}},
     "8":{"class_type":"KSampler","inputs":{"model":["7",0],"positive":["4",0],"negative":["5",0],"latent_image":["6",0],"seed":3000+i,"steps":8,"cfg":1.0,"sampler_name":"res_multistep","scheduler":"simple","denoise":1.0}},
     "9":{"class_type":"VAEDecode","inputs":{"samples":["8",0],"vae":["3",0]}},
     "10":{"class_type":"SaveImage","inputs":{"images":["9",0],"filename_prefix":f"e2p{i+1:02d}"}}}
def motion(base,i,image,seconds,seed=42):
    j=json.loads(json.dumps(base)); n=round(seconds*24/8)*8+1
    j['5']['inputs']['image']=image; j['11']['inputs']['length']=n; j['13']['inputs']['frames_number']=n
    j['18']['inputs']['noise_seed']=seed; j['28']['inputs']['noise_seed']=seed+1
    j['8']['inputs']['text']="2D animated horror cartoon, bold ink outlines, cel shading, same art style and same character as the image. One continuous shot, no cuts. "+M[i]+" Ambient sound only, no speech, no music."
    j['34']['inputs']['filename_prefix']=f"e2v{i+1:02d}"
    return j
