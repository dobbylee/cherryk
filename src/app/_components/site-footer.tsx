import Link from "next/link";

const footerLinks = [
  { href: { pathname: "/privacy" }, label: "Privacy" },
  { href: { pathname: "/terms" }, label: "Terms" },
] as const;

export function SiteFooter() {
  return (
    <footer className="mx-auto flex w-full max-w-6xl items-center justify-between gap-3 px-4 pt-2 pb-5 text-sm text-[var(--muted)] sm:px-6 lg:px-8 lg:pb-8">
      <p>© 2026 CherryK</p>
      <nav aria-label="Legal">
        <ul className="flex items-center gap-4">
          {footerLinks.map((link) => (
            <li key={link.href.pathname}>
              <Link
                className="inline-block py-2 font-semibold hover:text-[var(--accent-strong)]"
                href={link.href}
              >
                {link.label}
              </Link>
            </li>
          ))}
        </ul>
      </nav>
    </footer>
  );
}
