using System;
using Microsoft.AspNetCore.Http;





static class WebSecurity
{
    public const string ContentSecurityPolicy =
        "default-src 'self'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'; " +
        "object-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; " +
        "img-src 'self' data: blob: http: https:; media-src 'self' blob: http: https:; " +
        "connect-src 'self'; worker-src 'self'; manifest-src 'self'";

    public static void ApplySecurityHeaders(HttpContext context)
    {
        var headers = context.Response.Headers;
        headers["X-Content-Type-Options"] = "nosniff";
        headers["Referrer-Policy"] = "no-referrer";
        headers["X-Frame-Options"] = "DENY";
        headers["Permissions-Policy"] = "camera=(), microphone=(), geolocation=(), payment=(), usb=()";
        headers["Cross-Origin-Opener-Policy"] = "same-origin";
        headers["Cross-Origin-Resource-Policy"] = "same-origin";
        headers["X-Permitted-Cross-Domain-Policies"] = "none";
        headers["Content-Security-Policy"] = ContentSecurityPolicy;
        if (context.Request.IsHttps)
            headers["Strict-Transport-Security"] = "max-age=31536000; includeSubDomains";
    }

    public static bool IsStateChangingRequest(HttpContext context)
    {
        if (!HttpMethods.IsGet(context.Request.Method)
            && !HttpMethods.IsHead(context.Request.Method)
            && !HttpMethods.IsOptions(context.Request.Method))
            return true;
        
        return context.Request.Path.StartsWithSegments("/api/open-folder");
    }

    
    
    
    
    public static bool IsSameOriginApiRequest(HttpContext context)
    {
        var origin = context.Request.Headers.Origin.ToString().Trim();
        if (origin.Length > 0)
        {
            if (origin.Equals("null", StringComparison.OrdinalIgnoreCase)
                || !Uri.TryCreate(origin, UriKind.Absolute, out var parsed))
                return false;
            var expected = $"{context.Request.Scheme}://{context.Request.Host}";
            if (!string.Equals(parsed.GetLeftPart(UriPartial.Authority), expected,
                    StringComparison.OrdinalIgnoreCase))
                return false;
        }

        var site = context.Request.Headers["Sec-Fetch-Site"].ToString().Trim();
        if (site.Length > 0
            && !site.Equals("same-origin", StringComparison.OrdinalIgnoreCase)
            && !site.Equals("none", StringComparison.OrdinalIgnoreCase))
            return false;

        
        
        return true;
    }

    public static string ClientKey(HttpContext context)
    {
        var ip = context.Connection.RemoteIpAddress;
        if (ip is null) return "unknown";
        if (ip.IsIPv4MappedToIPv6) ip = ip.MapToIPv4();
        return ip.ToString();
    }
}





sealed class AuthFailureLimiter
{
    public const int MaxFailures = 10;
    public static readonly TimeSpan Window = TimeSpan.FromMinutes(5);
    public static readonly TimeSpan Lockout = TimeSpan.FromMinutes(5);

    private sealed class Entry
    {
        public int Failures;
        public DateTimeOffset WindowStart;
        public DateTimeOffset BlockedUntil;
        public DateTimeOffset LastSeen;
    }

    private readonly object _gate = new();
    private readonly Dictionary<string, Entry> _entries = new(StringComparer.Ordinal);
    private readonly Func<DateTimeOffset> _now;

    public AuthFailureLimiter(Func<DateTimeOffset>? now = null)
    {
        _now = now ?? (() => DateTimeOffset.UtcNow);
    }

    public bool IsBlocked(string key, out TimeSpan retryAfter)
    {
        retryAfter = TimeSpan.Zero;
        var now = _now();
        lock (_gate)
        {
            if (!_entries.TryGetValue(key, out var entry)) return false;
            if (entry.BlockedUntil > now)
            {
                retryAfter = entry.BlockedUntil - now;
                return true;
            }
            if (entry.BlockedUntil != default && entry.BlockedUntil <= now)
            {
                entry.Failures = 0;
                entry.BlockedUntil = default;
                entry.WindowStart = now;
            }
            if (entry.Failures == 0 && now - entry.LastSeen > Window) _entries.Remove(key);
            return false;
        }
    }

    public void RecordFailure(string key)
    {
        var now = _now();
        lock (_gate)
        {
            PruneLocked(now);
            if (!_entries.TryGetValue(key, out var entry))
            {
                entry = new Entry { WindowStart = now, LastSeen = now };
                _entries[key] = entry;
            }
            if (now - entry.WindowStart > Window)
            {
                entry.Failures = 0;
                entry.WindowStart = now;
            }
            entry.Failures++;
            entry.LastSeen = now;
            if (entry.Failures >= MaxFailures)
            {
                entry.BlockedUntil = now + Lockout;
                entry.Failures = 0;
                entry.WindowStart = now;
            }
        }
    }

    public void RecordSuccess(string key)
    {
        lock (_gate) _entries.Remove(key);
    }

    private void PruneLocked(DateTimeOffset now)
    {
        if (_entries.Count < 256) return;
        var stale = new List<string>();
        foreach (var (key, entry) in _entries)
        {
            if (entry.BlockedUntil > now) continue;
            if (now - entry.LastSeen > Window) stale.Add(key);
        }
        foreach (var key in stale) _entries.Remove(key);
    }
}
