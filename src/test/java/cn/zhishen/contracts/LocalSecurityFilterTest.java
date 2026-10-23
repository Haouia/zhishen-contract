package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;

class LocalSecurityFilterTest {
    @Test void interfaceAssetsArePublicButArbitraryFilesRemainPrivate()throws Exception{
        var filter=new LocalSecurityFilter(new ObjectMapper(),"",false,true);
        var publicPaths=java.util.Set.of("/assistant.js","/assistant-ui.css","/assets/terra-background.png");
        for(String path:new String[]{"/assistant.js","/assistant-ui.css","/assets/terra-background.png","/private-config.json","/assets/private-config.json","/assets/terra-background.png.bak"}){
            var request=new MockHttpServletRequest("GET",path);request.setServerPort(8086);request.setLocalPort(8086);request.setRemoteAddr("127.0.0.1");request.addHeader("Host","127.0.0.1:8086");var response=new MockHttpServletResponse();filter.doFilter(request,response,(req,res)->((MockHttpServletResponse)res).setStatus(200));assertEquals(publicPaths.contains(path)?200:404,response.getStatus());
            assertEquals("default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'",response.getHeader("Content-Security-Policy"));
        }
    }
    @Test void publicOriginRequiresSafePilotConfiguration() {
        var mapper=new ObjectMapper();
        assertThrows(IllegalArgumentException.class,()->new LocalSecurityFilter(mapper,"http://contracts.example",true,true));
        assertThrows(IllegalArgumentException.class,()->new LocalSecurityFilter(mapper,"https://contracts.example/path",true,true));
        assertThrows(IllegalArgumentException.class,()->new LocalSecurityFilter(mapper,"https://contracts.example",false,true));
        assertThrows(IllegalArgumentException.class,()->new LocalSecurityFilter(mapper,"https://contracts.example",true,false));
    }

    @Test void publicModeRequiresTrustedHttpsProxyAndSameOrigin() throws Exception {
        var filter=new LocalSecurityFilter(new ObjectMapper(),"https://contracts.example",true,true);
        assertEquals(200,status(filter,"contracts.example","https","https://contracts.example","127.0.0.1"));
        assertEquals(403,status(filter,"contracts.example",null,"https://contracts.example","127.0.0.1"));
        assertEquals(403,status(filter,"evil.example","https","https://contracts.example","127.0.0.1"));
        assertEquals(403,status(filter,"contracts.example","https","https://evil.example","127.0.0.1"));
        assertEquals(403,status(filter,"contracts.example","https","https://contracts.example","10.0.0.3"));
    }

    @Test void localModeStillAcceptsOnlyLoopbackHosts() throws Exception {
        var filter=new LocalSecurityFilter(new ObjectMapper(),"",false,false);
        assertEquals(200,status(filter,"127.0.0.1:8086",null,"http://127.0.0.1:8086","127.0.0.1"));
        assertEquals(403,status(filter,"contracts.example",null,"http://127.0.0.1:8086","127.0.0.1"));
    }

    private int status(LocalSecurityFilter filter,String host,String proto,String origin,String remote) throws Exception {
        var request=new MockHttpServletRequest("POST","/api/login");request.setServerPort(8086);request.setLocalPort(8086);request.setRemoteAddr(remote);
        request.addHeader("Host",host);if(proto!=null)request.addHeader("X-Forwarded-Proto",proto);
        if(origin!=null)request.addHeader("Origin",origin);
        var response=new MockHttpServletResponse();
        FilterChain chain=(req,res)->((MockHttpServletResponse)res).setStatus(200);
        filter.doFilter(request,response,chain);
        return response.getStatus();
    }
}
