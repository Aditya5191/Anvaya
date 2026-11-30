# Anvaya AI — Project Guide

## What This Is

**Android-MCP** is an accessibility-first Android automation server (56 MCP tools, 7 capability sets) that lets AI agents control any Android device via a Python FastMCP host + Kotlin companion app. We are now building **Anvaya AI** on top of it — a voice-first, multilingual, context-aware accessibility assistant for blind/visually impaired, elderly, and motor-disabled users in India.

## Existing Stack

- **Host MCP Server**: Python FastMCP, stdio transport, PolicyEngine, SQLite traces (`host-mcp/`)
- **Android Companion**: Kotlin, AccessibilityService, NotificationListenerService, Ktor bridge server on port 8765 (`android-companion/`)
- **Connection modes**: USB ADB, Wi-Fi (token-authenticated), Mock (testing)
- **56 tools**: app management, UI tree inspection, touch/navigation, events, native integrations (contacts/calendar/SMS), execution recovery, advanced controls

## Anvaya AI Layers (In Progress)

### Voice Control Layer
- **Input**: Wispr Flow for speech-to-text (runs on-device or hybrid)
- **Output**: Android TTS for spoken responses
- **Pipeline**: Wake/activate → Listen → Transcribe → Intent+Context → Execute via MCP → Verify → Speak result
- **Languages**: Hindi-English code-switching priority, expandable to other Indic languages

### Context/Memory Layer (Personal Context Graph)
- **Storage**: Local SQLite + FTS5 full-text search (v1), sqlite-vec + ONNX embeddings (v2)
- **Memory types**: semantic, episodic, working, procedural, prospective
- **Graph**: People, relationships, aliases, conversations, plans, preferences
- **Privacy**: All memory on-device, optional encrypted backup
- **Search**: FTS5 keyword search for v1, vector similarity search for v2 upgrade

### Agent/LLM Layer
- **Two modes**:
  - **Standalone (phone-only)**: Kotlin agent service inside companion app, calls LLM API over HTTPS, executes actions via local handlers directly (no MCP round-trip). This is the primary mode for end users.
  - **Tethered (PC+phone)**: Python agent on host-mcp side for developers/power users, uses existing MCP protocol.
- **Receives**: transcribed text + relevant context from memory graph
- **Decides**: intent, resolves references, picks handlers/tools to execute
- **Returns**: action results + spoken response text
- **Only network call**: HTTPS POST to LLM API (~2-5KB per turn)

### Onboarding & App Interface
- **Conversational onboarding**: spoken Q&A for language, pace, needs, style
- **Minimal visual UI**: high-contrast, large touch targets, TalkBack-compatible
- **Adaptive profiles**: blind=pure audio, motor-impaired=simplified touch, elderly=slower speech

## Architecture Principles

1. **Privacy-first**: No audio recording. Memory stays on-device. Only LLM prompts leave the phone (text only, no PII unless user consents).
2. **Modular**: Voice layer, context layer, and agent layer are independent — swap speech engine or LLM without touching others.
3. **Accessible**: Every UI element has content descriptions. No feature requires vision or fine motor control after setup.
4. **Offline-capable**: Core device control works without internet. LLM features degrade gracefully.

## Code Conventions

- Kotlin for Android (minSdk 29, targetSdk 35)
- Python 3.10+ for host-mcp server
- FastMCP for tool registration
- All new MCP tools follow the `register_*_tools(mcp, runtime)` pattern
- Policy checks on both host and device side
- No silent mutations by default

## Key Directories

```
android-companion/app/src/main/.../companion/
  anvaya/                           # NEW: Anvaya AI package (phone-first)
    agent/                          # LLM orchestrator, intent resolution
    context/                        # Context graph, memory DB, FTS5 search
    voice/                          # Wispr Flow integration, TTS output
    onboarding/                     # Conversational onboarding flow
    ui/                             # Accessible UI components
host-mcp/src/android_mcp/          # Python MCP server + tools (tethered mode)
  agent/                            # NEW: Python agent for tethered/dev mode
llm-proxy/                          # NEW: LLM proxy server (runs on PC)
  server.py                         # FastAPI proxy: Codex CLI auth → OpenAI/Anthropic API
  requirements.txt
```

## Running

```powershell
# Host server (mock mode, no phone)
cd host-mcp && python -m venv .venv && .\.venv\Scripts\Activate.ps1
pip install -e ".[dev]"
python -m android_mcp.server --mode mock

# Build + install companion app
.\scripts\build-and-install.ps1 -Install -Forward

# Tests
.\scripts\run-tests.ps1
```
