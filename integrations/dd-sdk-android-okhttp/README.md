# Datadog SDK instrumentation for OkHttp

See the dedicated [Datadog SDK instrumentation for OkHttp documentation][1] to learn how track network requests made by `OkHttp` library automatically.

[1]: https://docs.datadoghq.com/real_user_monitoring/android/advanced_configuration/?tab=kotlin#automatically-track-network-requests

## LLM tracking proof of concept

On the LLM POC branch, the classic `DatadogInterceptor` adds `llm.estimated_cost` to
JSON and streamed LLM resources when the response contains a recognized model and
both input and output token counts. The value is a `Double` in US dollars:
`(input tokens × input price + output tokens × output price) / 1,000,000`.

The table matches the iOS POC rates checked on December 2, 2026:

| Reported model prefix | Input US$/1M tokens | Output US$/1M tokens |
| --- | ---: | ---: |
| `gpt-4o-mini` | 0.15 | 0.60 |
| `claude-opus-5-5` | 4.00 | 20.00 |
| `gemini-3.5-flash-lite` | 0.30 | 2.50 |

The longest case-insensitive model prefix wins, including dated model versions.
Unknown models or missing usage omit the attribute; known zero usage reports zero.
Customer resource attributes take precedence over the calculated estimate.
This is an approximate standard-rate estimate: cached-input discounts, batch and
priority tiers are ignored, and the hardcoded rates can become outdated.
