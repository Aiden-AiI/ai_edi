import { beforeEach, expect, it } from "vitest"
import { act, renderHook } from "@testing-library/react"
import { goPartner, rememberedPartner, useRoute } from "../src/hooks/useRoute"
beforeEach(()=>{localStorage.clear();location.hash="#/dashboard"})
function navigate(hash:string){act(()=>{location.hash=hash;window.dispatchEvent(new HashChangeEvent("hashchange"))})}
it("remembers explicit partner across pages and reloads; URL selection wins",()=>{
 const hook=renderHook(useRoute)
 navigate("#/order-sync?partner=P1")
 expect(hook.result.current.partner).toBe("P1")
 navigate("#/flows")
 expect(hook.result.current.partner).toBe("P1")
 hook.unmount()
 const reloaded=renderHook(useRoute)
 expect(reloaded.result.current.partner).toBe("P1")
 navigate("#/messages?partner=P2")
 expect(rememberedPartner()).toBe("P2")
 navigate("#/partners")
 expect(reloaded.result.current.partner).toBe("")
 expect(rememberedPartner()).toBe("P2")
})
it("choosing all clears memory; closing partner dialog keeps it",()=>{
 goPartner("order-sync","P1")
 goPartner("partners","")
 expect(rememberedPartner()).toBe("P1")
 goPartner("order-sync","")
 expect(rememberedPartner()).toBe("")
 const hook=renderHook(useRoute)
 expect(hook.result.current.partner).toBe("")
 navigate("#/flows")
 expect(hook.result.current.partner).toBe("")
})
