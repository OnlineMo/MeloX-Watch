import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import "./index.css";
import App from "./App";
import { initLocal } from "./local/store";

// 本地音乐索引、歌单与设置独立持久化（mx-local-v1），启动时先恢复
initLocal();

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <App />
  </StrictMode>
);
