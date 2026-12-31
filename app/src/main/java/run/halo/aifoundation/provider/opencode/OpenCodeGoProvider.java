package run.halo.aifoundation.provider.opencode;

import org.springframework.stereotype.Component;

/** OpenCode Go subscription model gateway. */
@Component
public class OpenCodeGoProvider extends AbstractOpenCodeProvider {

    @Override
    public String getProviderType() {
        return "opencode-go";
    }

    @Override
    public String getDisplayName() {
        return "OpenCode Go";
    }

    @Override
    public String getDescription() {
        return "OpenCode Go 订阅模型网关，支持对话、嵌入与决策模型。";
    }

    @Override
    public String getWebsiteUrl() {
        return "https://opencode.ai/go";
    }

    @Override
    public String getDocumentationUrl() {
        return "https://opencode.ai/docs/console/go";
    }

    @Override
    public String getDefaultBaseUrl() {
        return "https://opencode.ai/inference/go";
    }
}
