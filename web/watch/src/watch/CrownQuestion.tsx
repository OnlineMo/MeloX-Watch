import { useEffect, useRef, useState } from "react";
import { Page, Row } from "../components/ui";
import { getState, player } from "../store/store";

/** 未确认的设备声明只在本地结清；旧首问行不能修改已确认的答案。 */
export function CrownQuestion() {
  const [failed, setFailed] = useState(false);
  const answering = useRef(false);
  const current = useRef(true);
  useEffect(() => {
    current.current = true;
    return () => { current.current = false; };
  }, []);
  const answer = (hasCrown: boolean) => {
    if (!current.current || document.hidden || answering.current || getState().settings.hasCrown !== null) return;
    answering.current = true;
    const saved = player.setCrownPresence(hasCrown);
    if (!saved) {
      answering.current = false;
      setFailed(true);
    }
  };
  return <div className="mx-crown-question" role="dialog" aria-modal="true" aria-label="是否有表冠？">
    <Page title="是否有表冠？" back={false}>
      <Row title="有表冠" onClick={() => answer(true)} />
      <Row title="无表冠" onClick={() => answer(false)} />
      {failed && <div className="mx-crown-question-error" role="alert">无法保存，请重试。</div>}
    </Page>
  </div>;
}
