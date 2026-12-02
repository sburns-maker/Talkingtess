# Canonical voice
Source: https://github.com/sburns-maker/screen-to-same-studio/blob/main/src/lib/live-voice-design.ts
Existing Living World voice is a project-owned GPT-Live voice configured by GPT_LIVE_VOICE_TESS; legacy speech provider uses OPENAI_API_KEY and VOICE_TESS. Neither is a locally trained model. Do not copy keys or enable paid calls.
Preserve the original voice direction: primarily American pronunciation with subtle southern-English vowels and measured cadence; clear, warm, quietly confident, understated dry wit, gentle melodic variation and natural pauses.
For the local trial, put the authorized canonical WAV in private/tess-reference.wav (ignored by Git). Run voice/setup.ps1 in PowerShell, then:
```powershell
.\.venv-voice\Scripts\python.exe voice/local_voice.py --reference private/tess-reference.wav --output private/tess-test.wav --text "Oh, hello. I was just making coffee."
```
The first run downloads model weights. This is an experimental CPU baseline, not a validated exact clone, streaming engine or application integration. Listen to the result and measure latency before choosing a permanent engine. No paid inference fallback. Only use voice references you have permission to reproduce.
