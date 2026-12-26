import { SectionError, SectionLoading } from "@/app/_components/page-section";

export function LoadMore({
  errorMessage,
  label,
  list: { hasError, hasMore, isLoading, loadMore },
  loadingMessage,
}: {
  errorMessage: string;
  label: string;
  list: {
    hasError: boolean;
    hasMore: boolean;
    isLoading: boolean;
    loadMore: () => void;
  };
  loadingMessage: string;
}) {
  if (isLoading && !hasMore) {
    return <SectionLoading message={loadingMessage} />;
  }
  if (hasError) {
    return <SectionError message={errorMessage} onRetry={loadMore} />;
  }
  // aria-disabled keeps the focus here while the next page loads.
  return hasMore ? (
    <button
      aria-disabled={isLoading}
      className="button-secondary w-full sm:w-fit"
      onClick={loadMore}
      type="button"
    >
      {isLoading ? loadingMessage : label}
    </button>
  ) : null;
}
