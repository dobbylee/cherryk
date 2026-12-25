import { headers } from "next/headers";
import type { ReactNode } from "react";
import { AdminAuthError, requireAdminAccount } from "@/lib/api/adminAccess";
import {
  AdminAccessMessage,
  SIGN_IN_LABEL,
  SIGN_IN_MESSAGE,
} from "./_components/admin-access-message";
import { AdminSessionRecovery } from "./_components/admin-session-recovery";

export default async function AdminQuizzesLayout({
  children,
}: Readonly<{ children: ReactNode }>) {
  const requestHeaders = await headers();

  try {
    await requireAdminAccount(
      new Request("http://localhost/admin/quizzes", {
        headers: requestHeaders,
      }),
    );
  } catch (error) {
    if (error instanceof AdminAuthError) {
      return <AdminAccessDenied error={error} />;
    }

    throw error;
  }

  return children;
}

function AdminAccessDenied({ error }: { error: AdminAuthError }) {
  switch (error.code) {
    case "session_expired":
      return <AdminSessionRecovery />;
    case "unauthorized":
      return (
        <AdminAccessMessage
          homeLabel={SIGN_IN_LABEL}
          message={SIGN_IN_MESSAGE}
        />
      );
    case "onboarding_required":
      return (
        <AdminAccessMessage message="Finish setting up your account to continue." />
      );
    case "forbidden":
      return (
        <AdminAccessMessage message="This Google account does not have admin access." />
      );
  }
}
