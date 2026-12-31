package run.halo.aifoundation.provider.opencode;

import org.springframework.stereotype.Component;

/** OpenCode Zen pay-as-you-go model gateway. */
@Component
public class OpenCodeZenProvider extends AbstractOpenCodeProvider {

    @Override
    public String getProviderType() {
        return "opencode";
    }

    @Override
    public String getDisplayName() {
        return "OpenCode Zen";
    }

    @Override
    public String getDescription() {
        return "OpenCode Zen 按量计费模型网关，支持对话、嵌入与决策模型。";
    }

    @Override
    public String getWebsiteUrl() {
        return "https://opencode.ai/zen";
    }

    @Override
    public String getDocumentationUrl() {
        return "https://opencode.ai/docs/console/models";
    }

    @Override
    public String getDefaultBaseUrl() {
        return "https://opencode.ai/inference";
    }
}
