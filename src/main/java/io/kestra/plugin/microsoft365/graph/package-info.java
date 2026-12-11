@PluginSubGroup(
    title = "Graph",
    description = """
        Generic Microsoft Graph API access. Call any Graph endpoint (v1.0 or beta) with automatic authentication,
        token renewal, throttling retries and pagination, and run thousands of requests through JSON batching
        (`$batch`) with automatic chunking, dependency handling and per-request retries.
        """,
    categories = {
        PluginSubGroup.PluginCategory.INFRASTRUCTURE
    }
)
package io.kestra.plugin.microsoft365.graph;

import io.kestra.core.models.annotations.PluginSubGroup;
