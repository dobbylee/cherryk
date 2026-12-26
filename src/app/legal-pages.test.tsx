import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { POLICY_EFFECTIVE_DATE } from "@/app/_components/policy-page";
import { SiteFooter } from "@/app/_components/site-footer";
import PrivacyPage from "@/app/privacy/page";
import TermsPage from "@/app/terms/page";

describe("legal pages and footer", () => {
  it("links every page to the public legal notices", () => {
    const markup = renderToStaticMarkup(<SiteFooter />);

    expect(markup).toContain('href="/privacy"');
    expect(markup).toContain('href="/terms"');
    expect(markup).toContain("© 2026 CherryK");
    expect(markup).toContain('aria-label="Legal"');
  });

  it("shows a real effective date", () => {
    expect(POLICY_EFFECTIVE_DATE).toMatch(
      /^(January|February|March|April|May|June|July|August|September|October|November|December) \d{1,2}, \d{4}$/,
    );
  });

  it("describes the implemented account, OCR, AI, analytics, and retention boundaries", () => {
    const markup = renderToStaticMarkup(<PrivacyPage />);

    expect(markup).toContain("Google account identifier");
    expect(markup).toContain("does not persist the original image");
    expect(markup).toContain("NAVER Cloud CLOVA OCR");
    expect(markup).toContain("the time zone you had chosen");
    expect(markup).toContain(
      "A correction you delete in Progress is removed right away.",
    );
    expect(markup).toContain("its learning activity right away");
    expect(markup).not.toContain("browser’s time zone");
    expect(markup).toContain("Korea region");
    expect(markup).toContain("Oracle Corporation · Chuncheon, South Korea");
    expect(markup).toContain("Nginx and OCI security access metadata");
    expect(markup).toContain('href="mailto:privacy_kr_grp@oracle.com"');
    expect(markup).toContain("OpenAI OpCo, LLC · United States");
    expect(markup).toContain("store: false");
    expect(markup).toContain("abuse-monitoring logs for up to 30 days");
    expect(markup).toContain("Vercel Inc. · United States");
    expect(markup).toContain("request content such as correction text");
    expect(markup).toContain("retained for no more than 30 days");
    expect(markup).toContain("discarded after 24 hours");
    expect(markup).toContain(
      "approximate location (country, region, and city)",
    );
    expect(markup).toContain("prompt cache may hold encrypted data");
    expect(markup).toContain(
      "Functional Software, Inc. (Sentry) · Germany and United States",
    );
    expect(markup).toContain(
      "do not include your account details, your writing or images, cookies, or error messages",
    );
    expect(markup).toContain("We set Sentry not to store it.");
    expect(markup).toContain("no more than 90 days");
    expect(markup).toContain(
      "may block error reports sent from your browser without affecting",
    );
    expect(markup).toContain('href="mailto:compliance@sentry.io"');
    expect(markup).toContain("Google Workspace");
    expect(markup).toContain("PostgreSQL database");
    expect(markup).toContain(`Effective ${POLICY_EFFECTIVE_DATE}`);
    expect(markup).toContain(
      "retained on OCI in the Chuncheon region for no more than 7 days",
    );
    expect(markup).toContain(
      "an encrypted copy may also be kept in OCI Object Storage in the same region",
    );
    expect(markup).toContain("administrator-only access");
    expect(markup).toContain("to confirm that a backup can be recovered");
    expect(markup).toContain(
      "in an isolated temporary environment on OCI in the same region",
    );
    expect(markup).toContain(
      "the restored data is deleted as soon as the check ends",
    );
    expect(markup).toContain("OCI PostgreSQL storage is required");
    expect(markup).toContain("completes a valid request within 30 days");
    expect(markup).toContain('href="mailto:admin@cherryk.kr"');
  });

  it("describes sign-in cookies, devices, security events, and their retention", () => {
    const markup = renderToStaticMarkup(<PrivacyPage />);

    for (const cookie of [
      "CHERRYK_ACCESS",
      "CHERRYK_REFRESH",
      "CHERRYK_OAUTH",
      "XSRF-TOKEN",
    ]) {
      expect(markup).toContain(`<code>${cookie}</code>`);
    }
    expect(markup).toContain("expire 90 days after the last renewal");
    expect(markup).toContain("expires after 10 minutes");
    expect(markup).toContain(
      "do not include your IP address or the full browser user agent",
    );
    expect(markup).toContain("a device expires 90 days after its last use");
    expect(markup).toContain("Security events:</strong> up to 90 days");
    expect(markup).toContain(
      "expire 90 days after your last activity with that method",
    );
    expect(markup).not.toMatch(/session cookie/i);
  });

  it("describes the age requirement and account controls in Settings", () => {
    const privacy = renderToStaticMarkup(<PrivacyPage />);
    const terms = renderToStaticMarkup(<TermsPage />);

    expect(privacy).toContain("when you confirmed that you are 14 or older");
    expect(privacy).toContain("not your date of birth");
    expect(privacy).toContain("download a copy of your account");
    expect(privacy).toContain("You can delete your account in Settings");
    expect(privacy).toContain("deleted data can remain in backups until then");
    expect(privacy).toContain(
      "an account or correction deleted after that backup was made could reappear",
    );
    expect(privacy).toContain("about 24 hours after your last activity");
    expect(terms).toContain("about 24 hours after your last activity");
    expect(privacy).not.toContain("currently the only way");
    expect(terms).toContain("You must be 14 or older to use CherryK");
    expect(terms).toContain("can delete your account in Settings");
  });

  it("states the service rules and generated-output limitations", () => {
    const markup = renderToStaticMarkup(<TermsPage />);

    expect(markup).toContain("Terms of Service");
    expect(markup).toContain(`Effective ${POLICY_EFFECTIVE_DATE}`);
    expect(markup).toContain("AI and OCR limitations");
    expect(markup).toContain('href="/privacy"');
    expect(markup).toContain('href="mailto:admin@cherryk.kr"');
  });
});
