/**
 * PROVISIONAL light palette tokens for the Hearth Fit Account web app (`app.hearthfit.app`).
 *
 * Derived from the Blue Steel light design tokens (`design/brand/palettes.json`) as a
 * Phase 1 placeholder. All light-theme color values for the account web app are isolated
 * in this single file so final light palette tokens can drop in without code changes.
 */
export interface AccountThemePalette {
  bg: string;
  surface: string;
  raised: string;
  border: string;
  text: string;
  muted: string;
  accent: string;
  onAccent: string;
  danger: string;
  success: string;
}

export const PROVISIONAL_LIGHT_TOKENS: AccountThemePalette = {
  bg: "#f0f4f8",
  surface: "#ffffff",
  raised: "#e4edf7",
  border: "#d1dce7",
  text: "#101925",
  muted: "#4e6073",
  accent: "#0964bb",
  onAccent: "#ffffff",
  danger: "#af2e42",
  success: "#0a7156",
};
