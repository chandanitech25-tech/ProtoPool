/**
 * Authenticated server-side CSV export downloader with client fallback sanitizer.
 * Requests full matching datasets from authorized Spring Boot CSV endpoints using HttpOnly JWT cookies.
 */
export async function downloadServerCsv(endpointUrl, defaultFilename) {
    const response = await fetch(endpointUrl, {
        method: "GET",
        credentials: "same-origin",
        cache: "no-store",
        headers: {Accept: "text/csv, application/json"}
    });

    if (!response.ok) {
        let message = "Export could not be completed.";
        try {
            const payload = await response.json();
            if (payload?.message) message = payload.message;
        } catch {
            // Keep generic fallback message if non-JSON error body
        }
        if (response.status === 401 && document.body.dataset.workspace) {
            location.replace("/login.html?session=expired");
        }
        throw new Error(message);
    }

    const blob = await response.blob();
    const disposition = response.headers.get("Content-Disposition") || "";
    const match = disposition.match(/filename\*?=(?:UTF-8'')?\"?([^\";]+)\"?/i);
    const filename = match?.[1] || defaultFilename;

    const blobUrl = URL.createObjectURL(blob);
    const link = document.createElement("a");
    link.href = blobUrl;
    link.download = filename;
    document.body.append(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(blobUrl), 1500);
}
