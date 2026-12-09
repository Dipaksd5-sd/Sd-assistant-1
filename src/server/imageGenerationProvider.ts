import { ai } from "./geminiClient.ts";

export interface ImageGenerationResult {
  configured: boolean;
  providerName: string;
  refinedPrompt: string;
  message: string;
  imageBase64?: string;
  mimeType?: string;
}

export interface ImageGenerationProvider {
  readonly name: string;
  isConfigured(): boolean;
  generate(refinedPrompt: string): Promise<ImageGenerationResult>;
}

/**
 * Default safe provider when no external image-generation provider is configured.
 * Strictly follows the no-fake-image policy: never returns a placeholder or fake image.
 */
class UnconfiguredImageProvider implements ImageGenerationProvider {
  readonly name = "Unconfigured";
  isConfigured(): boolean {
    return false;
  }
  async generate(refinedPrompt: string): Promise<ImageGenerationResult> {
    return {
      configured: false,
      providerName: this.name,
      refinedPrompt,
      message:
        "No image-generation provider is currently configured. Your prompt has been refined and saved to AI Workspace—configure IMAGE_GEN_PROVIDER (and a billing-enabled image API key) to receive real generated image files.",
    };
  }
}

/**
 * Modular Gemini image-generation provider used ONLY when IMAGE_GEN_PROVIDER=gemini
 * is explicitly configured in server environment variables.
 */
class GeminiConfiguredImageProvider implements ImageGenerationProvider {
  readonly name = "GeminiImageProvider";

  isConfigured(): boolean {
    return (
      process.env.IMAGE_GEN_PROVIDER === "gemini" &&
      Boolean(process.env.GEMINI_API_KEY)
    );
  }

  async generate(refinedPrompt: string): Promise<ImageGenerationResult> {
    if (!this.isConfigured()) {
      return new UnconfiguredImageProvider().generate(refinedPrompt);
    }
    const model = process.env.IMAGE_GEN_MODEL || "gemini-3.1-flash-lite-image";
    const response = await ai.models.generateContent({
      model,
      contents: { parts: [{ text: refinedPrompt }] },
    });

    for (const part of response.candidates?.[0]?.content?.parts ?? []) {
      if ((part as { thought?: boolean }).thought) continue;
      if (part.inlineData?.data) {
        return {
          configured: true,
          providerName: this.name,
          refinedPrompt,
          message: "Image generated successfully.",
          imageBase64: part.inlineData.data,
          mimeType: part.inlineData.mimeType ?? "image/png",
        };
      }
    }

    return {
      configured: true,
      providerName: this.name,
      refinedPrompt,
      message: "Configured image provider responded without an image binary.",
    };
  }
}

export function getActiveImageGenerationProvider(): ImageGenerationProvider {
  const geminiProvider = new GeminiConfiguredImageProvider();
  if (geminiProvider.isConfigured()) {
    return geminiProvider;
  }
  return new UnconfiguredImageProvider();
}

export async function refineImagePrompt(naturalRequest: string): Promise<string> {
  try {
    const response = await ai.models.generateContent({
      model: "gemini-4-hydrogen",
      contents: `Convert this natural-language request (may be Hindi, Hinglish, or English) into a single vivid, detailed English image-generation prompt (max 60 words, no markdown, no quotes): "${naturalRequest}"`,
    });
    return (response.text ?? naturalRequest).trim() || naturalRequest;
  } catch {
    return naturalRequest.trim();
  }
}
