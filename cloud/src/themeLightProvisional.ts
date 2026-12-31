/**
 * Refined Blue Steel light palette tokens for the Hearth Fit Account web app
 * (`app.hearthfit.app`) from Pixel's light-mode specification (design sign-off pending).
 *
 * All light-theme color values for the account web app are isolated in this single
 * file so future light palette adjustments drop in without code changes elsewhere.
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
  onCaution: string;
  danger: string;
  success: string;
  plateShadow: string;
}

export const PROVISIONAL_LIGHT_TOKENS: AccountThemePalette = {
  bg: "#edf2f7",
  surface: "#f8fafc",
  raised: "#e2ebf4",
  border: "#c6d4e3",
  text: "#101925",
  muted: "#45576b",
  accent: "#0858a8",
  onAccent: "#ffffff",
  onCaution: "#ffffff",
  danger: "#a8243a",
  success: "#07654b",
  plateShadow: "0 1px 2px rgba(16, 25, 37, 0.06), 0 4px 12px rgba(16, 25, 37, 0.05)",
};
