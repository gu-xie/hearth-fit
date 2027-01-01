import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import "./styles/tokens.css";
import "./styles/app.css";
import { App } from "./App";
import { bootstrapOwnerTokenFromHash } from "./api";
import { VaultWelcome } from "./views/VaultWelcome";

const launch = new URLSearchParams(location.hash.slice(1));
const welcome = launch.get("welcome") === "1";
const showDevices = launch.get("devices") === "1";
bootstrapOwnerTokenFromHash();

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    {welcome ? <VaultWelcome /> : <App showDevices={showDevices} />}
  </StrictMode>,
);
