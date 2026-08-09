package com.nearbuy.interceptor;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.StrUtil;
import com.nearbuy.dto.UserDTO;
import com.nearbuy.entity.User;
import com.nearbuy.utils.UserHolder;
import org.apache.ibatis.plugin.Interceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.nearbuy.utils.RedisConstants.LOGIN_USER_KEY;
import static com.nearbuy.utils.RedisConstants.LOGIN_USER_TTL;

@Component
public class LoginInterceptor implements HandlerInterceptor {

    @Autowired
    private StringRedisTemplate redisTemplate;

    //作用是拦截那些只有登录才能访问的URL，并做出判断，如果thread local中有值（第一层拦截器存的），放行，没值拦截
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
//        Object user = request.getSession().getAttribute("user");
//
//        // 2  判空
//        if (user == null) {
//            return false;  // 未登录
//        }
//
//// 3  强转User (可以,因为实际就是 User)
//        User user1 = (User) user;
//
//// 4  创建新的 UserDTO 对象 (手动拷贝字段)
//        UserDTO userDTO = new UserDTO(
//                user1.getId(),           // User 中提供id
//                user1.getNickName(),     // User 中提供nickName
//                user1.getIcon()          // User 中提供icon
//        );
//
//        UserHolder.saveUser(userDTO);







//        String token = request.getHeader("authorization");
//        if (StrUtil.isBlank(token)){
//            response.setStatus(401);
//        }
//
//        String key = LOGIN_USER_KEY + token;
//
//        Map<Object, Object> userMap = redisTemplate.opsForHash().entries(key);
//        if (userMap.isEmpty()){
//            response.setStatus(401);
//            return false;
//        }
//
//        UserDTO userDTO = BeanUtil.fillBeanWithMap(userMap, new UserDTO(), false);
//
//        UserHolder.saveUser(userDTO);
//
//        redisTemplate.expire(key,LOGIN_USER_TTL, TimeUnit.MINUTES);
//
//        return true;

        if (UserHolder.getUser() == null){
            System.out.println("user holder为空");
            response.setStatus(401);
            return false;
        }

        return true;

    }



}
