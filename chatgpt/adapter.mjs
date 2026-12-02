// Adapter for the official SIWC local runtime, injected by the desktop host.
// The host must supply an OS-protected, locally configured createChatGPT client.
// No tokens, API keys, network proxy, or commercial mode are exposed here.
export function personalProvider(client) {
  let busy = false;
  let blocked = false;
  async function exclusive(fn) {
    if (busy) throw new Error("Another ChatGPT operation is running.");
    busy = true;
    try { return await fn(); } finally { busy = false; }
  }
  return {
    async connect() {
      return exclusive(async () => {
        const s = await client.signIn();
        if (!s.sharing) throw new Error("ChatGPT plan usage permission was not granted.");
        blocked = false;
        return { connected: true };
      });
    },
    async models() {
      return exclusive(async () => {
        if (!(await client.getSession()).sharing) return [];
        return (await client.listModels()).map(m => m.slug);
      });
    },
    async reply({model, messages, mode = "personal"}) {
      if (mode !== "personal") throw new Error("Subscription provider is personal only.");
      if (blocked) throw new Error("Plan limit reached; review ChatGPT Settings > Usage or select local AI.");
      if (!Array.isArray(messages) || messages.length < 1 || messages.length > 20 ||
          messages.some(m => !["user","assistant"].includes(m.role) || typeof m.content !== "string" || m.content.length > 8000))
        throw new Error("Invalid conversation history.");
      return exclusive(async () => {
        if (!(await client.getSession()).sharing) throw new Error("Connect and authorize ChatGPT plan usage first.");
        if (!(await client.listModels()).some(m => m.slug === model)) throw new Error("Model is not available.");
        try {
          const result = await client.streamResponse({model, input: messages.map(m => ({role:m.role,content:m.content})), instructions:"You are Tess, a warm and witty AI assistant. Be accurate and transparent."});
          if (typeof result.text !== "string" || !result.text.trim()) throw new Error("Empty completed response.");
          return result.text;
        } catch (e) {
          if (e?.code === "subscription_sharing_usage_limit_exceeded" || e?.status === 429) blocked = true;
          throw e;
        }
      });
    }
  };
}
