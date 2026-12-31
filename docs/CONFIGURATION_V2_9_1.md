# Mini TESS v2.9.1 — Configuration Reference

All settings persist in `talkingtess_v2_prefs` (`SharedPreferences`), while durable notes and conversation history persist in `talkingtess_v2.sqlite` (`DB_VERSION = 1`). Installing v2.9.1 over v2.7.0 or v2.9.0 retains all existing models, Kokoro voices, reflex audio cache, settings, notes, and chat history.

## Personality & Conversation
| Setting | Key | Default | Range / Notes |
|---------|-----|---------|---------------|
| Personality Preset | `personality_preset` | `SNARKY_DESKTOP` | `SNARKY_DESKTOP`, `WARM_WITTY`, `DEADPAN_MINIMAL`, `CHEERFUL_HELPER` |
| Sarcasm Level | `sarcasm_level` | `0.65` | `0.0..1.0` |
| Spontaneity Level | `spontaneity_level` | `0.50` | `0.0..1.0` |
| Family-Friendly Mode | `family_friendly` | `true` | `false` enables casual adult roommate profanity & edgy reflexes |
| Instant Reflex Cache | `reflex_mode_enabled` | `true` | Pre-cached natural voice reactions |

## Autonomy, Quiet Hours & Privacy
| Setting | Key | Default | Range / Notes |
|---------|-----|---------|---------------|
| Autonomous Companion Mode | `autonomy_enabled` | `false` | Master opt-in toggle for proactive remarks/news |
| Autonomy Cooldown | `autonomy_cooldown_min` | `5` | `2..60` minutes between autonomous utterances |
| Quiet Hours Enabled | `quiet_hours_enabled` | `true` | Forces `SLEEP` state and blocks unsolicited speech |
| Quiet Hours Start / End | `quiet_hours_start` / `quiet_hours_end` | `22` / `7` | `0..23` local hour (wraps past midnight) |
| Spontaneous Desk Banter | `desk_banter_enabled` | `false` | Opt-in banter with mic off |
| Ambient Mic (`Arm mic`) | Session-only | `false` | Explicit opt-in; green **`MIC`** indicator shown when active |
| Camera Presence Checks | Session-only | `false` | Explicit opt-in; amber **`CAM`** indicator shown when active |

## Proactive News & Internet Lookups
| Setting | Key | Default | Range / Notes |
|---------|-----|---------|---------------|
| Proactive News Radar | `proactive_news_enabled` | `false` | Requires 2+ matching independent sources among CNN, BBC News, The Guardian |
| News Polling Interval | `news_poll_interval_min` | `20` | `10..120` minutes (UI slider `10..60` min) |
| Default Weather City | `default_weather_city` | `""` | Optional; falls back to user-approved memory city note |

**Verified Public Endpoints (keyless HTTPS, no paid APIs):**
- BBC News World RSS: `https://feeds.bbci.co.uk/news/world/rss.xml`
- The Guardian World RSS: `https://www.theguardian.com/world/rss`
- CNN Google News Sitemap: `https://www.cnn.com/sitemap/news.xml` *(replaces broken/stale `rss.cnn.com`)*
- Open-Meteo Geocoding & Forecast: `https://geocoding-api.open-meteo.com`, `https://api.open-meteo.com`
- DuckDuckGo Instant Answer & Wikipedia REST Summary fallback: `https://api.duckduckgo.com`, `https://en.wikipedia.org`

## ESP32 Pan/Tilt Enclosure
| Setting | Key | Default | Safety / Range |
|---------|-----|---------|----------------|
| Enable Head Controller | `esp32_head_enabled` | `false` | Master hardware bridge toggle |
| Simulated Mode | `esp32_simulated_mode` | `true` | Safe in-memory simulator when no ESP32 is connected |
| BLE Address | `esp32_device_address` | `""` | MAC address of `MiniTess-Head` |
| Pan / Tilt GPIO | `esp32_pan_pin` / `esp32_tilt_pin` | `18` / `19` | `0..39` (must match firmware & physical assembly) |
| Pan Soft Limits | `esp32_pan_min_deg` / `esp32_pan_max_deg` | `-45°` / `+45°` | Hard clamped inside `[-65°, +65°]` |
| Tilt Soft Limits | `esp32_tilt_min_deg` / `esp32_tilt_max_deg` | `-15°` / `+20°` | Hard clamped inside `[-25°, +30°]` |
| Neutral Trim Offsets | `esp32_pan_neutral_offset` / `esp32_tilt_neutral_offset` | `0°` / `0°` | `[-20°, +20°]` |
| Axis Inversion | `esp32_invert_pan` / `esp32_invert_tilt` | `false` / `false` | Matches bracket mounting orientation |
| Max Speed Cap | `esp32_max_speed_dps` | `95` | `15..180` °/s |
| Calibrated Flag | `esp32_calibrated` | `false` | Persists after user confirms mechanical clearance |
| Live Motion Armed | *(in-memory only)* | **`false` on boot** | Intentionally never persisted across cold restarts |

## AI, Voice & Display (Preserved from v2.7.0 / v2.9.0)
- `backend_mode` (`AUTO_SMART` default), `selected_model_id` (`qwen3-1.7b-q4km`), `context_size` (`2048`).
- `voice_engine_mode` (`AUTO_NEURAL`), `selected_voice_pack_id` (`kokoro-int8-v1_0`), `selected_voice_id`, `speech_speed`.
- `reduced_motion` (`false`): when `true`, disables OLED Lissajous pixel drift and extra head bobbing.
- `show_captions` (`true`), `speak_replies` (`true`), `hands_free_loop` (`false`).
