import type { UserLevel } from "@/lib/contracts/common";

export const UserLevelLabels: Record<
  UserLevel,
  { name: string; description: string }
> = {
  beginner: {
    name: "Beginner",
    description: "I read Hangul and write short, simple sentences.",
  },
  lower_intermediate: {
    name: "Lower intermediate",
    description: "I write about everyday topics with basic grammar.",
  },
  intermediate: {
    name: "Intermediate",
    description: "I connect ideas and write longer paragraphs.",
  },
};
